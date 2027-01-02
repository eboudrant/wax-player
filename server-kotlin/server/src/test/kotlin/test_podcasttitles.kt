/** Shorter titles of episodes (server/podcasttitles.py), with invented ones. */
package test_podcasttitles

import base.*
import org.junit.Test
import server.*
import server.podcasttitles.beginning
import server.podcasttitles.once
import server.podcasttitles.short
import testing.*

fun shown(titles: List<String>, name: String = "Night Drive"): List<String> {
    val begins = beginning(titles, name)
    return titles.map { t -> short(t, begins, name) }
}


class Titles : TestCase() {
    @Test fun test_said_twice() {
        for ((title, is_) in listOf(
            Pair("Otto Brandt : Otto Brandt - 1987", "Otto Brandt - 1987"),
            Pair("Otto Brandt : Night Drive - Special : Otto Brandt : Night Drive - Special - 1987/96", "Otto Brandt : Night Drive - Special - 1987/96"),
            Pair("Fog: FOG - part 2", "FOG - part 2"),
            Pair("Fog: Foghorns", "Fog: Foghorns"),
            Pair("Fog", "Fog"),
            Pair("7: 7 rules for sleep", "7: 7 rules for sleep"),
            Pair("10 / 10", "10 / 10"),
            Pair("", ""),
        )) {
            assertEqual(once(title), is_)
        }
    }

    @Test fun test_what_nearly_all_begin_with() {
        val titles = listOf("Rain", "Fog lights", "The coast road", "Kitchen", "Hum").map { x -> "Otto Brandt : Night Drive - $x" }
        assertEqual(shown(titles), listOf("Rain", "Fog lights", "The coast road", "Kitchen", "Hum"))
        val special = "Otto Brandt : Night Drive - Special : Otto Brandt : Night Drive - Special - 1987/96"
        assertEqual(shown((titles + listOf(special))).last(), "Special - 1987/96")
        assertEqual(shown((titles + listOf("Our new app"))).last(), "Our new app", "one that is another stays whole")
        assertEqual(shown(titles.cut(0, 4)), titles.cut(0, 4), "too few to tell")
        val others = mutableListOf("A talk", "Another talk")
        assertEqual(shown(titles + others), titles + others, "five of seven are not nearly all")
    }

    @Test fun test_the_first_words_of_the_name_after_a_sign() {
        val months = "Jan. Feb. March April May June July Aug. Sept. Oct. Nov. Dec.".split()
        val plain = listOf(2024, 2025, 2026).flatMap { year -> months.map { m -> "Otto Brandt : Night Drive $m $year" } }.cut(0, 30)
        val special = listOf("Otto Brandt : Night Drive - Special : Otto Brandt : Night Drive - Special - 1987/96") * 6
        val got = shown((plain + special + listOf("Our new app")), "Night Drive with Otto Brandt")
        assertEqual(Triple(got[0], got[29], got.cut(30)), Triple("Jan. 2024", "June 2026", listOf("Special - 1987/96") * 6 + listOf("Our new app")))
        val cooks = listOf("cook", "sew", "sing", "wait", "sail").map { x -> "How to $x" }
        assertEqual(shown(cooks, "How to live"), cooks, "only after a sign")
        val titles = listOf("rain", "fog", "road", "hum", "sea").map { x -> "Ida : The $x" }
        assertEqual(shown(titles, "The Harbour Hour")[0], "The rain")
    }

    @Test fun test_the_name_without_a_sign() {
        assertEqual(shown((0 until 5).map { n -> "Night Drive $n: Fog" }), (0 until 5).map { n -> "$n: Fog" })
        assertEqual(shown((0 until 5).map { n -> "Night Drive #$n Fog" })[0], "#0 Fog")
        for ((name, titles) in listOf(
            Pair("Why", listOf("Why Rain matters", "Why Fog stays", "Why roads end", "Why we hum", "Why the sea is loud")),
            Pair("Night Drive", listOf("Night Drive with Rain", "Night Drive and the key", "Night Drive is ending", "Night Drive or not", "Night Drive in May")),
            Pair("MASSSTRASSE", (0 until 5).map { n -> "Maßstraße $n Fog Rain" }),  // other letters, as long
        )) {
            assertEqual(shown(titles, name), titles)
        }
        assertEqual(shown((0 until 5).map { n -> "Night Drives $n: Fog" })[0], "Night Drives 0: Fog", "only between words")
    }

    @Test fun test_never_only_a_number_or_nothing() {
        for (titles in listOf((0 until 9).map { n -> "Night Drive $n" }, (0 until 9).map { n -> "Night Drive - $n" }, listOf("Night Drive") * 9, listOf("") * 9, listOf("Night Drive - ") * 9)) {
            assertEqual(shown(titles), titles)
        }
        assertEqual(shown(listOf("Night Drive - Fog") * 8 + listOf("Night Drive - 9")).last(), "Night Drive - 9")
    }

    @Test fun test_words_that_many_begin_with() {
        var titles: List<String>
        for (first in listOf("The", "How to", "Episode")) {
            titles = listOf("rain", "fog", "road", "hum", "sea").map { x -> "$first $x" }
            assertEqual(shown(titles), titles)
        }
        titles = mutableListOf("Sea-saw", "Sea-side", "Sea-bed", "Sea-gull", "Sea-weed")
        assertEqual(shown(titles), titles)
    }

    /** Whatever is in them: never an empty one, never with something that was not there, and at once. */
    @Test fun test_a_strangers_titles() {
        val parts = listOf("a - ", "- ", ": ", "| a", " ", "((((", "[a] ", "‮", "‏ - ", "e\u0301", "\ud83d ", "\u0000", "Night Drive ", "İ : ")
        val began = time.monotonic()
        for (part in parts) {
            for (more in listOf("", "x", "Fog: ")) {
                val one = podcastfeed.line(part.repeat(300).cut(0, 300) + more)
                for (titles in listOf(listOf(one) * 1000, (0 until 1000).map { n -> "$one$n" })) {
                    val got = shown(titles)
                    assertEqual(len(got), len(titles))
                    for ((title, is_) in titles.zip(got)) {
                        assertTrue(title.endsWith(is_) && is_.isNotEmpty() == title.isNotEmpty(), Pair(title, is_))
                    }
                }
            }
        }
        assertLess(time.monotonic() - began, 150)  // 84 podcasts of 1000 episodes: some seconds. Python's limit is 60; 43 were seen in Java on a busy machine
    }

    @Test fun test_twice_as_many_take_twice_as_long() {
        fun looks(n: Int): Int {
            val parts = patch(podcasttitles, "_parts", wraps = original(podcasttitles, "_parts")) { parts ->
                beginning((0 until n).map { x -> "Night Drive - $x fog" }, "Night Drive")
                parts
            }
            return parts.callCount
        }

        assertEqual(Pair(looks(100), looks(1000)), Pair(100, 1000))
    }
}
