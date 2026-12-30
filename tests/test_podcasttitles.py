"""Shorter titles of episodes (server/podcasttitles.py), with invented ones."""

import time
import unittest
from unittest import mock

from server import podcastfeed, podcasttitles
from server.podcasttitles import beginning, once, short


def shown(titles, name="Night Drive"):
    begins = beginning(titles, name)
    return [short(t, begins, name) for t in titles]


class Titles(unittest.TestCase):
    def test_said_twice(self):
        for title, is_ in (
            ("Otto Brandt : Otto Brandt - 1987", "Otto Brandt - 1987"),
            ("Otto Brandt : Night Drive - Special : Otto Brandt : Night Drive - Special - 1987/96", "Otto Brandt : Night Drive - Special - 1987/96"),
            ("Fog: FOG - part 2", "FOG - part 2"),
            ("Fog: Foghorns", "Fog: Foghorns"),
            ("Fog", "Fog"),
            ("7: 7 rules for sleep", "7: 7 rules for sleep"),
            ("10 / 10", "10 / 10"),
            ("", ""),
        ):
            self.assertEqual(once(title), is_)

    def test_what_nearly_all_begin_with(self):
        titles = [f"Otto Brandt : Night Drive - {x}" for x in ("Rain", "Fog lights", "The coast road", "Kitchen", "Hum")]
        self.assertEqual(shown(titles), ["Rain", "Fog lights", "The coast road", "Kitchen", "Hum"])
        special = "Otto Brandt : Night Drive - Special : Otto Brandt : Night Drive - Special - 1987/96"
        self.assertEqual(shown([*titles, special])[-1], "Special - 1987/96")
        self.assertEqual(shown([*titles, "Our new app"])[-1], "Our new app", "one that is another stays whole")
        self.assertEqual(shown(titles[:4]), titles[:4], "too few to tell")
        others = ["A talk", "Another talk"]
        self.assertEqual(shown(titles + others), titles + others, "five of seven are not nearly all")

    def test_the_first_words_of_the_name_after_a_sign(self):
        months = "Jan. Feb. March April May June July Aug. Sept. Oct. Nov. Dec.".split()
        plain = [f"Otto Brandt : Night Drive {m} {year}" for year in (2024, 2025, 2026) for m in months][:30]
        special = ["Otto Brandt : Night Drive - Special : Otto Brandt : Night Drive - Special - 1987/96"] * 6
        got = shown([*plain, *special, "Our new app"], "Night Drive with Otto Brandt")
        self.assertEqual((got[0], got[29], got[30:]), ("Jan. 2024", "June 2026", ["Special - 1987/96"] * 6 + ["Our new app"]))
        cooks = [f"How to {x}" for x in ("cook", "sew", "sing", "wait", "sail")]
        self.assertEqual(shown(cooks, "How to live"), cooks, "only after a sign")
        titles = [f"Ida : The {x}" for x in ("rain", "fog", "road", "hum", "sea")]
        self.assertEqual(shown(titles, "The Harbour Hour")[0], "The rain")

    def test_the_name_without_a_sign(self):
        self.assertEqual(shown([f"Night Drive {n}: Fog" for n in range(5)]), [f"{n}: Fog" for n in range(5)])
        self.assertEqual(shown([f"Night Drive #{n} Fog" for n in range(5)])[0], "#0 Fog")
        for name, titles in (
            ("Why", ["Why Rain matters", "Why Fog stays", "Why roads end", "Why we hum", "Why the sea is loud"]),
            ("Night Drive", ["Night Drive with Rain", "Night Drive and the key", "Night Drive is ending", "Night Drive or not", "Night Drive in May"]),
            ("MASSSTRASSE", [f"Ma\u00dfstra\u00dfe {n} Fog Rain" for n in range(5)]),  # other letters, as long
        ):
            self.assertEqual(shown(titles, name), titles)
        self.assertEqual(shown([f"Night Drives {n}: Fog" for n in range(5)])[0], "Night Drives 0: Fog", "only between words")

    def test_never_only_a_number_or_nothing(self):
        for titles in ([f"Night Drive {n}" for n in range(9)], [f"Night Drive - {n}" for n in range(9)], ["Night Drive"] * 9, [""] * 9, ["Night Drive - "] * 9):
            self.assertEqual(shown(titles), titles)
        self.assertEqual(shown(["Night Drive - Fog"] * 8 + ["Night Drive - 9"])[-1], "Night Drive - 9")

    def test_words_that_many_begin_with(self):
        for first in ("The", "How to", "Episode"):
            titles = [f"{first} {x}" for x in ("rain", "fog", "road", "hum", "sea")]
            self.assertEqual(shown(titles), titles)
        titles = ["Sea-saw", "Sea-side", "Sea-bed", "Sea-gull", "Sea-weed"]
        self.assertEqual(shown(titles), titles)

    def test_a_strangers_titles(self):
        """Whatever is in them: never an empty one, never with something that was not there, and at once."""
        parts = ("a - ", "- ", ": ", "| a", " ", "((((", "[a] ", "\u202e", "\u200f - ", "e\u0301", "\ud83d ", "\0", "Night Drive ", "\u0130 : ")
        began = time.monotonic()
        for part in parts:
            for more in ("", "x", "Fog: "):
                one = podcastfeed.line((part * 300)[:300] + more)
                for titles in ([one] * 1000, [f"{one}{n}" for n in range(1000)]):
                    for title, is_ in zip(titles, shown(titles), strict=True):
                        self.assertTrue(title.endswith(is_) and bool(is_) == bool(title), (title, is_))
        self.assertLess(time.monotonic() - began, 60)  # 84 podcasts of 1000 episodes: some seconds

    def test_twice_as_many_take_twice_as_long(self):
        def looks(n):
            with mock.patch.object(podcasttitles, "_parts", wraps=podcasttitles._parts) as parts:
                beginning([f"Night Drive - {x} fog" for x in range(n)], "Night Drive")
            return parts.call_count

        self.assertEqual((looks(100), looks(1000)), (100, 1000))


if __name__ == "__main__":
    unittest.main()
