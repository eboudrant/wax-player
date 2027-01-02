/** Listening statistics from the history: days, streaks, sessions, the weekday by hour grid in the listener's time
 * zone, what was heard (genre, decade, format, age of the music), skips and albums played start to finish. */
package test_listenstats

import base.*
import org.junit.Test
import server.*
import testing.*

val UTC = datetime.UTC


fun ts(y: Int, m: Int, d: Int, h: Int = 12, mi: Int = 0): Double {
    return datetime.datetime(y, m, d, h, mi, tzinfo = UTC).timestamp()
}


fun row(n: Any?, start: Double, outcome: String = "finished", heard: Int = 200, album: String = "K1", track: Any? = null, year: Int = 1999, genre: String = "Jazz", codec: String = "flac", rate: Int = 44100, bits: Int = 16): Dict {
    return dictOf(
        "id" to n, "track_path" to (track or { "$album/${f(n, "02")}.flac" }), "album_key" to album, "title" to "Song ${s(n)}", "artist" to "Artist", "album" to album,
        "duration" to 200, "started_at" to start, "ended_at" to start + heard, "listened" to heard, "outcome" to outcome,
        "counted" to int(heard >= 100), "genre" to genre, "year" to year, "codec" to codec, "sample_rate" to rate, "bits" to bits,
        "track_id" to n, "album_id" to 1, "art_hash" to "h", "album_artist" to "Artist",
    )
}


val LIB = dictOf("albums" to 10, "tracks" to 100, "album_tracks" to dictOf("K1" to 3, "K2" to 3))


class ListenStatsTest : TestCase() {
    @Test fun test_days_streaks_and_sessions() {
        val rows = mutableListOf(
            row(1, ts(2026, 12, 1, 20)),
            row(2, ts(2026, 12, 1, 20, 4)),   // same session: starts right after
            row(3, ts(2026, 12, 2, 9)),
            row(4, ts(2026, 12, 3, 9)),
            row(5, ts(2026, 12, 5, 9)),  // gap on the 4th: the streak starts again
        )
        val s = listenstats.compute(rows, LIB as Dict, now = float(ts(2026, 12, 6, 8)))
        assertEqual(s["per_day"].map { d -> d["day"] }, listOf("2026-12-01", "2026-12-02", "2026-12-03", "2026-12-05"))
        assertEqual(s.dict("busiest_day")["day"], "2026-12-01")
        assertEqual(s["streak"], dictOf("current" to 1, "longest" to 3, "longest_end" to "2026-12-03"))
        assertEqual(s["sessions"], 4)
        assertEqual(s.dict("longest_session")["listens"], 2)
        assertEqual(s.dict("totals")["seconds"], 1000)
        val later = listenstats.compute(rows, LIB as Dict, now = float(ts(2026, 12, 8, 8)))
        assertEqual(later.dict("streak")["current"], 0, "no listening yesterday or today")
    }

    @Test fun test_time_zone_moves_days_and_hours() {
        val rows = mutableListOf(row(1, ts(2026, 12, 2, 3)))  // Wednesday 03:00 UTC = Tuesday 19:00 in California
        val s = listenstats.compute(rows, LIB as Dict, now = float(ts(2026, 12, 2, 4)), zone = listenstats.zoneOf("", int(-480)))
        assertEqual(s.list<Any?>("per_day")[0]["day"], "2026-12-01")
        assertEqual(s.list<Any?>("heatmap")[1][19], 200, "Tuesday, 7 pm")
    }

    @Test fun test_summer_has_its_own_time() {
        val paris = listenstats.zoneOf("Europe/Paris")
        val s = listenstats.compute(listOf(row(1, ts(2026, 6, 30, 22, 30))), LIB as Dict, now = float(ts(2026, 12, 2)), zone = paris)  // 1 July, 00:30 in Paris
        assertEqual(s.list<Any?>("per_day")[0]["day"], "2026-07-01")
        assertEqual(s.list<Any?>("heatmap")[2][0], 200, "Wednesday, midnight")
        assertEqual(s["tz"], 60, "today's")
    }

    @Test fun test_a_zone_that_is_none() {
        for (name in listOf("", "Europe", "Mars/Olympus", "../../etc/passwd", "/etc/passwd", "a".repeat(5000), "GMT+02:00")) {
            assertEqual(listenstats.zoneOf(name as String, 120).utcoffset(null), datetime.timedelta(hours = 2), name)
        }
    }

    @Test fun test_what_was_heard() {
        val rows = mutableListOf(
            row(1, ts(2026, 1, 1), year = 2026, genre = "Jazz; Bop"),
            row(2, ts(2026, 1, 2), year = 1975, genre = "", codec = "mp3", rate = 44100, bits = 0, track = "K1/02.mp3"),
            row(3, ts(2026, 1, 3), year = 0, heard = 50, outcome = "skipped", rate = 96000, bits = 24),
        )
        val s = listenstats.compute(rows, LIB as Dict, now = float(ts(2026, 1, 4)))
        assertEqual(items(s["genres"]).associate { g -> g["label"] to g["seconds"] }, dictOf("Jazz" to 250, "Unknown" to 200))
        assertEqual(s["decades"].map { d -> d["label"] }, listOf("1970s", "2020s", "Unknown"))
        assertEqual(s["quality"].map { q -> q["label"] }.toMutableSet(), mutableSetOf("CD quality", "Lossy", "Hi-res"))
        assertEqual(s["formats"].map { f -> f["label"] }.toMutableSet(), mutableSetOf("FLAC", "MP3"))
        assertEqual(s["ages"].map { a -> a["label"] }, listOf("Same year", "50 years or more"))
    }

    @Test fun test_names_in_other_capital_letters_are_one() {
        val rows = mutableListOf(row(1, ts(2026, 1, 1), genre = "Hip Hop", heard = 150), row(2, ts(2026, 1, 2), genre = "HIP HOP"), row(3, ts(2026, 1, 3), genre = "hip hop", heard = 100))
        for ((r, name) in rows.zip(listOf("Bicep", "BICEP", "bicep"))) {
            r["album_artist"] = name
        }
        val s = listenstats.compute(rows, LIB as Dict, now = float(ts(2026, 1, 4)))
        assertEqual(s["genres"], listOf(dictOf("label" to "HIP HOP", "seconds" to 450)), "called as it was heard most")
        assertEqual(s.dict("totals")["artists"], 1)
    }

    @Test fun test_skips_and_full_albums() {
        val t = ts(2026, 3, 1)
        val rows = mutableListOf(
            row(1, t, track = "K1/01"), row(2, t + 300, track = "K1/02"), row(3, t + 600, track = "K1/03"),   // K1 start to finish
            row(4, t + 900, album = "K2", track = "K2/01"), row(5, t + 1200, album = "K2", track = "K2/02", outcome = "skipped", heard = 20),
            row(6, t + 1300, album = "K2", track = "K2/03"),   // K2 had a skip: not played start to finish
            row(7, t + 1600, album = "K2", track = "K2/02", outcome = "skipped", heard = 10),
        )
        val s = listenstats.compute(rows, LIB as Dict, now = float(t + 2000))
        assertEqual(s["full_albums"], 1)
        assertEqual(s.list<Any?>("top_full_albums")[0]["album"], "K1")
        assertAlmostEqual(s["skip_rate"] as Number, truediv(2, 7))
        assertEqual(s.list<Any?>("most_skipped")[0]["title"], "Song 5")
        assertEqual(Pair(s.list<Any?>("most_skipped")[0]["skips"], s.list<Any?>("most_skipped")[0]["listens"]), Pair(2, 2))
        assertAlmostEqual(s["completion"] as Number, (5 * 1 + 0.1 + 0.05) / 7)
    }

    @Test fun test_empty() {
        val s = listenstats.compute(listOf(), LIB as Dict, now = float(ts(2026, 1, 1)))
        assertEqual(s.dict("totals")["listens"], 0)
        assertIsNone(s["busiest_day"])
        assertIsNone(s["skip_rate"])
    }

    @Test fun test_a_list_of_genres_counts_for_its_first() {
        val rows = mutableListOf(row(1, ts(2026, 1, 1), genre = "Folk"), row(2, ts(2026, 1, 2), genre = "Folk, Chamber pop"), row(3, ts(2026, 1, 3), genre = "Folk/Jazz"))
        assertEqual(listenstats.compute(rows, LIB as Dict, now = float(ts(2026, 1, 4)))["genres"].map { g -> g["label"] }, listOf("Folk"))
    }

    @Test fun test_a_clock_that_was_ahead_does_not_move_the_days_after() {
        var s: Any? = null
        with_(tempfile.TemporaryDirectory()) { tmp ->
            val c = database.connect(Path(tmp) / "library.db", Path(tmp) / "user.db")
            try {
                c.execute("INSERT INTO albums (id, key, title, artist, folder) VALUES (1, 'k', 'Mixes', 'Ada', '.')")
                c.execute("INSERT INTO tracks (path, folder, mtime, size, title, duration, album_id, home_key) VALUES ('a.flac', '.', 0, 1, 'A', 200, 1, 'k')")
                val track = c.execute("SELECT id FROM tracks").fetchone()[0]
                for (at in listOf(ts(2027, 12, 1), ts(2026, 12, 1), ts(2026, 12, 2), ts(2026, 12, 3))) {
                    var listen: Long? = null
                    patch(time, "time", { at }) {
                        listen = history.openListen(long(track), 0.0, "x")
                    }
                    patch(time, "time", { at + 200 }) {
                        history.updateListen(listen!!, 200.0, 200.0, true, "finished")
                    }
                }
                s = listenstats.listeningStats(now = ts(2026, 12, 3, 1))
            } finally {
                c.close()
                database._conn = null
            }
        }
        assertEqual(s["per_day"].map { d -> d["day"] }, listOf("2026-12-01", "2026-12-02", "2026-12-03", "2027-12-01"))
    }

    @Test fun test_a_long_track_that_goes_on_counts_from_when_its_sound_began() {
        var s: Any? = null
        with_(tempfile.TemporaryDirectory()) { tmp ->
            val c = database.connect(Path(tmp) / "library.db", Path(tmp) / "user.db")
            try {
                c.execute("INSERT INTO albums (id, key, title, artist, folder) VALUES (1, 'k', 'Mixes', 'Ada', '.')")
                c.execute(
                    "INSERT INTO tracks (path, folder, mtime, size, title, duration, album_id, home_key) VALUES ('a.flac', '.', 0, 1, 'Mix', 7200, 1, 'k')",
                )
                val began = ts(2026, 12, 20, 0, 10)
                var listen: Long? = null
                patch(time, "time", { began }) {
                    listen = history.openListen(long(c.execute("SELECT id FROM tracks").fetchone()[0]), 6600.0, "x")
                }
                patch(time, "time", { began + 300 }) {
                    history.updateListen(listen!!, 6900.0, 300.0, true, "stopped")
                }
                s = listenstats.listeningStats(now = began + 400)
            } finally {
                c.close()
                database._conn = null
            }
        }
        assertEqual(s["per_day"].map { d -> d["day"] }, listOf("2026-12-20"))
        assertEqual(s["longest_session"]["end"] - s["longest_session"]["start"], 300)
    }
}


/** How old a record was when it was heard, and what a file is. */
class SortingTest : TestCase() {
    @Test fun test_the_age_of_a_record_by_its_year() {
        for ((age, words) in listOf(Pair(-1, 0), Pair(0, 0), Pair(1, 1), Pair(4, 1), Pair(5, 2), Pair(19, 2), Pair(20, 3), Pair(49, 3), Pair(50, 4))) {
            assertEqual(listenstats._age(2000 + age, 2000), listenstats.AGES[words], age)
        }
        assertIsNone(listenstats._age(2000, 0))
    }

    @Test fun test_what_a_file_is_by_its_name_and_codec() {
        assertEqual(listOf(Pair("a/b.FLAC", ""), Pair("a.m4a", "aac"), Pair("a.m4a", "alac"), Pair("a.ogg", "vorbis"), Pair("noext", "")).map { (path, codec) -> libstats._formatOf(path, codec) },
                         listOf("FLAC", "AAC", "ALAC", "VORBIS", "?"))
    }

    @Test fun test_lossy_cd_and_hi_res() {
        for ((args, words) in listOf(Pair(Triple("MP3", 96000, 24), "Lossy"), Pair(Triple("FLAC", 0, 16), "Unknown"), Pair(Triple("FLAC", 44100, 16), "CD quality"),
                            Pair(Triple("FLAC", 48000, 0), "CD quality"), Pair(Triple("FLAC", 44100, 24), "Hi-res"), Pair(Triple("FLAC", 96000, 16), "Hi-res"))) {
            assertEqual(libstats.qualityOf(args.first, args.second, args.third), words, args)
        }
        assertEqual(
            listOf(Pair(44100, 16), Pair(0, 24), Pair(96000, 0), Pair(0, 0)).map { (rate, bits) -> libstats._resolution(rate, bits) }, listOf("16 bit / 44.1 kHz", "24 bit / ? kHz", "96 kHz", "? kHz"),
        )
        assertIsNone(libstats._albumRef(null))
    }

    @Test fun test_each_named_folder_has_only_its_own_size_also_with_a_wildcard_in_its_name() {
        val tmp = tempfile.TemporaryDirectory()
        addCleanup { tmp.cleanup() }
        database.connect(Path(tmp.name) / "library.db", Path(tmp.name) / "user.db")
        val c = database.conn()
        for ((n, x_) in listOf(Pair("A/1.flac", 1), Pair("@a_b/A/1.flac", 10), Pair("@axb/A/1.flac", 100)).withIndex()) {
            val (path, size) = x_
            c.execute("INSERT INTO tracks (id, path, folder, mtime, size, title) VALUES (?, ?, 'A', 0, ?, 't')", n + 1, path, size)
        }
        c.commit()
        assertEqual(libstats._folderSizes(listOf(dictOf("name" to ""), dictOf("name" to "a_b"), dictOf("name" to "none"))), dictOf("" to 1, "a_b" to 10, "none" to 0))
    }
}
