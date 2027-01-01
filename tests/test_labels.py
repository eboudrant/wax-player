"""The label an album came out on first: which release counts, what is asked of MusicBrainz (a pretend one), how it is kept.
Every name is invented, and nothing leaves this computer."""

import http.client
import io
import json
import sqlite3
import tempfile
import time
import unittest
import urllib.error
import urllib.parse
from pathlib import Path
from unittest import mock

from server import config, database, labels, metadata, scanner, userdata


def number(n: int) -> str:
    return f"{n:08x}-0000-4000-8000-000000000000"


NAMES = {1: "Harbour Tapes", 2: "Paper Moon Records", 3: "Big Company", 4: "Lantern Editions"}


def release(date=None, *names, status="Official"):
    """names: numbers of NAMES, or None for "no label"; none at all: MusicBrainz does not know."""
    lines = [{"catalog-number": "X 1", "label": {"id": number(n) if n else labels.NO_LABEL, "name": NAMES.get(n, "[no label]")}} for n in names]
    r = {"id": number(900), "status": status, "label-info": lines}
    return r if date is None else {**r, "date": date}


class WhichLabelTest(unittest.TestCase):
    def first(self, *releases):
        found, date = labels.first_label(list(releases))
        return [x["name"] for x in found], date

    def test_the_first_release_not_a_later_edition(self):
        self.assertEqual(self.first(release("2011-02-01", 3), release("1994-06-06", 1), release("2002", 2)), (["Harbour Tapes"], "1994-06-06"))

    def test_a_year_alone_comes_after_the_days_known_in_it(self):
        self.assertEqual(self.first(release("1994", 3), release("1994-06", 2), release("1994-06-06", 1)), (["Harbour Tapes"], "1994-06-06"))
        self.assertEqual(self.first(release("1994", 3), release("1995-01-01", 1)), (["Big Company"], "1994"))

    def test_a_date_in_other_digits_is_none(self):
        self.assertEqual(self.first(release("１９９４", 3)), (["Big Company"], ""))

    def test_a_date_known_in_part(self):
        self.assertEqual(self.first(release("1994-??-06", 1), release("2011-01-01", 3)), (["Harbour Tapes"], "1994"))

    def test_two_labels_together_in_their_order_and_each_once(self):
        self.assertEqual(self.first(release("1994", 2, 3, 2)), (["Paper Moon Records", "Big Company"], "1994"))

    def test_several_on_the_first_day(self):
        day = "1994-06-06"
        self.assertEqual(
            self.first(release(day, 3), release(day, 2, 1), release(day, 1, 2), release(day, 2, 1)), (["Paper Moon Records", "Harbour Tapes"], day)
        )
        self.assertEqual(self.first(release(day, 1), release(day, 3, 2), release(day, 3, 4))[0][0], "Big Company", "on two of three")
        self.assertEqual(self.first(release(day, None), release(day, 3)), (["Big Company"], day))
        self.assertEqual(self.first(release(day), release(day, 3)), (["Big Company"], day))

    def test_not_known_for_the_first_one(self):
        self.assertEqual(self.first(release("1994-01-01"), release("1994-09-01", 1)), (["Harbour Tapes"], "1994-09-01"))
        self.assertEqual(self.first(release("1994-01-01"), release("2009-09-01", 3)), ([], ""), "a later year says nothing about the first")

    def test_published_without_a_label(self):
        self.assertEqual(self.first(release("1994-01-01", None), release("1994-09-01", 3)), ([], "1994-01-01"))

    def test_only_official_releases(self):
        self.assertEqual(
            self.first(release("1990", 4, status="Bootleg"), release("1994", 1), release("1993", 3, status="Promotion")), (["Harbour Tapes"], "1994")
        )
        self.assertEqual(self.first(release("1994", 1, status=None)), (["Harbour Tapes"], "1994"))

    def test_without_any_date_only_when_all_agree(self):
        self.assertEqual(self.first(release(None, 1), release("", 1)), (["Harbour Tapes"], ""))
        self.assertEqual(self.first(release(None, 1), release(None, 2)), ([], ""))
        self.assertEqual(self.first(), ([], ""))

    def test_names_from_outside_are_only_short_words(self):
        r = release("1994", 1)
        r["label-info"] = [
            {"label": {"id": number(1), "name": " Harbour\n\x00 Tapes " + "x" * 500}},
            {"label": {"id": "../../else", "name": "Else"}},
            {"label": {"id": number(2), "name": ""}},
            {"label": {"id": number(3)}},
            {"label": None},
            "no line",
        ]
        found, _ = labels.first_label([r, "no release", {"date": 7, "status": None}])
        self.assertEqual(len(found), 1)
        self.assertEqual(found[0]["name"], ("Harbour Tapes " + "x" * 500)[: labels.LONGEST])


class LabelsTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.asked, self.releases, self.trouble = [], {}, lambda n: None
        for target, name, value in (
            (config, "DATA_DIR", Path(self.tmp.name)),
            (config, "METADATA_ONLINE", True),
            (labels, "PAUSE", 0),
            (labels, "_failed", {}),
            (metadata.urllib.request, "urlopen", self.musicbrainz),
            (metadata.time, "sleep", lambda s: None),
        ):
            p = mock.patch.object(target, name, value)
            p.start()
            self.addCleanup(p.stop)
        self.c = database.connect(Path(self.tmp.name) / "library.db")

    def musicbrainz(self, request, timeout=0):
        self.asked.append(request)
        if error := self.trouble(len(self.asked)):
            raise error
        q = dict(urllib.parse.parse_qsl(urllib.parse.urlsplit(request.full_url).query))
        there = self.releases.get(q["release-group"], [])
        page = there[int(q["offset"]) : int(q["offset"]) + int(q["limit"])]
        return io.BytesIO(json.dumps({"release-count": len(there), "releases": page}).encode())

    def album(self, title, n=0, added=1, status="found"):
        key = f"Folder\x1f{title}"
        self.c.execute("INSERT INTO albums (key, title, artist, folder, added_at) VALUES (?, ?, 'Ada Reyes', 'Folder', ?)", (key, title, added))
        self.c.commit()
        if status:
            metadata.store(key, {"status": status, **({"mbid": number(n)} if n else {})})
        return key

    def names(self, key):
        return [x["name"] for x in labels.of_album(key)]

    def titles(self):
        return [a["key"].partition("\x1f")[2] for a in labels.albums_to_ask()]

    def test_only_the_albums_number_is_sent(self):
        self.releases[number(7)] = [release("1994", 1)]
        key = self.album("Low Tide", 7)
        self.assertEqual(labels.run_pass(), (1, 1, True))
        self.assertEqual(self.names(key), ["Harbour Tapes"])
        (request,) = self.asked
        url = urllib.parse.urlsplit(request.full_url)
        self.assertEqual((url.scheme, url.netloc, url.path), ("https", "musicbrainz.org", "/ws/2/release"))
        self.assertEqual(dict(urllib.parse.parse_qsl(url.query)), {"release-group": number(7), "inc": "labels", "fmt": "json", "limit": "100", "offset": "0"})
        self.assertEqual((request.get_method(), request.data), ("GET", None))
        self.assertEqual(dict(request.header_items()), {"User-agent": metadata.USER_AGENT, "Accept": "application/json"})

    def test_all_the_releases_of_an_album_with_many(self):
        self.releases[number(7)] = [release("2005", 3)] * 130 + [release("1994", 1)]
        self.assertEqual(len(labels.releases(number(7))), 131)
        self.assertEqual(len(self.asked), 2)
        self.releases[number(8)] = [release("2005", 3)] * 5000
        self.asked.clear()
        labels.releases(number(8))
        self.assertEqual(len(self.asked), labels.MAX_PAGES)

    def test_half_an_answer_is_none(self):
        key = self.album("Low Tide", 7)
        first = {"release-count": 101, "releases": [release("2005", 3)] * 100}
        for second in ({"error": "x"}, {}, {"release-count": 101, "releases": []}, {"releases": [release("1994", 1)]}):
            with mock.patch.object(metadata, "http_json", side_effect=[first] + [second] * 20):
                self.assertEqual(labels.run_pass(), (0, 0, False), second)
            self.assertEqual((self.names(key), self.titles()), ([], ["Low Tide"]))

    def test_two_copies_are_asked_for_once(self):
        self.releases[number(7)] = [release("1994", 1)]
        keys = [self.album("Low Tide", 7), self.album("Low Tide (copy)", 7)]
        self.assertEqual(labels.run_pass(), (2, 2, True))
        self.assertEqual(([self.names(k) for k in keys], len(self.asked)), ([["Harbour Tapes"]] * 2, 1))

    def test_how_far_the_asking_is(self):
        self.releases[number(7)] = [release("1994", 1)]
        seen = []
        self.trouble = lambda n: seen.append(labels.state())  # a look at each request
        self.album("Not found", 0, status="not_found")
        for n in (7, 8):
            self.album(f"Album {n}", n)
        was = labels.progress()[0]
        labels.run_pass()
        self.assertEqual(labels.progress(), (was + 4, False), "its beginning, two albums, its end")
        labels.run_pass()
        self.assertEqual(labels.progress()[0], was + 4, "nothing was asked")
        self.assertEqual(seen, [{"running": True, "done": 1, "total": 3}, {"running": True, "done": 2, "total": 3}])
        self.assertEqual(labels.state(), {"running": False, "done": 3, "total": 3})
        with mock.patch.object(labels, "_store", side_effect=OSError("disk full")):
            self.album("Album 9", 9)
            self.assertRaises(OSError, labels.run_pass)
        self.assertFalse(labels.state()["running"], "nothing is looked for any more")

    def test_who_is_asked_for(self):
        self.releases[number(7)] = [release("1994", 1)]
        self.album("Known", 7, added=1)
        self.album("None there", 8, added=2)
        self.album("Newest", 7, added=3)
        self.album("Not found", 0, status="not_found")
        self.album("Not looked up yet", status="")
        self.assertEqual(self.titles(), ["Newest", "None there", "Known"])
        self.assertEqual(labels.run_pass(), (3, 2, True))
        self.assertEqual(self.titles(), [])
        self.c.execute("UPDATE u.album_labels SET checked_at = ?", (time.time() - 31 * 86400,))
        self.assertEqual(self.titles(), ["None there"], "found once is enough")

    def test_another_match_is_asked_for_anew(self):
        self.releases = {number(7): [release("1994", 1)], number(8): [release("1999", 2)]}
        key = self.album("Low Tide", 7)
        labels.run_pass()
        metadata.store(key, {"status": "found", "mbid": number(8)})
        self.assertEqual(self.titles(), ["Low Tide"])
        self.assertEqual(self.names(key), [], "the other album's label is not shown meanwhile")
        labels.run_pass()
        self.assertEqual(self.names(key), ["Paper Moon Records"])
        metadata.store(key, {"status": "not_found"})
        self.assertEqual((self.names(key), self.titles()), ([], []))

    def test_who_asks_for_a_pass(self):
        self.album("Low Tide", 7)
        album = database.query("SELECT id FROM albums")[0]["id"]
        with mock.patch.object(labels, "request_pass") as wanted, mock.patch.object(metadata, "fetch_album_info") as answer:
            for info, times in (({"status": "found", "mbid": number(7)}, 0), ({"status": "not_found"}, 0), ({"status": "found", "mbid": number(8)}, 1)):
                answer.return_value = info
                metadata.enrich(album)
                self.assertEqual(wanted.call_count, times, info)
        with (
            mock.patch.object(labels, "request_pass") as wanted,
            mock.patch.object(metadata, "threading") as threads,
            mock.patch.object(metadata, "_trigger") as trigger,
            mock.patch.multiple("server.discogs", request_pass=mock.DEFAULT),
            mock.patch("server.covers.run_auto_pass", return_value=0),
            mock.patch("server.boxsets.run_pass", return_value=0),
            mock.patch.object(metadata, "run_pass", return_value=0),
        ):
            trigger.wait.side_effect = [None, SystemExit]
            metadata.start_background()
            with self.assertRaises(SystemExit):
                threads.Thread.call_args.kwargs["target"]()
        wanted.assert_called_once()

    def test_a_number_that_is_none_goes_nowhere(self):
        key = self.album("Odd")
        metadata.store(key, {"status": "found", "mbid": "x&inc=else"})
        self.assertEqual(labels.run_pass(), (0, 0, True))
        with self.assertRaises(ValueError):
            labels.releases("x&inc=else")
        self.assertEqual(self.asked, [])

    def test_offline_asks_nothing(self):
        self.album("Low Tide", 7)
        with mock.patch.object(config, "METADATA_ONLINE", False):
            self.assertEqual(labels.run_pass(), (0, 0, True))
        self.assertEqual(self.asked, [])

    def test_too_busy_is_tried_again_and_then_given_up(self):
        busy = urllib.error.HTTPError("https://musicbrainz.org/", 503, "busy", {}, None)
        self.addCleanup(busy.close)
        for n in range(8):
            self.releases[number(10 + n)] = [release("1994", 1)]
            self.album(f"Album {n}", 10 + n)
        self.trouble = lambda n: busy if n <= 2 else None
        self.assertEqual(labels.run_pass(), (8, 8, True), "busy twice, then an answer")
        self.c.execute("DELETE FROM u.album_labels")
        self.asked.clear()
        self.trouble = lambda n: busy
        with mock.patch("builtins.print"):
            self.assertEqual(labels.run_pass(), (0, 0, False))
        self.assertEqual(len(self.asked), 3 * labels.MAX_FAILURES)
        self.assertEqual(len(self.titles()), 8, "nothing is written down about an album that was not answered")

    def test_those_that_always_fail_do_not_keep_the_others_waiting(self):
        for n in range(5):
            self.album(f"Bad {n}", 20 + n, added=9)
        for n in range(3):
            self.album(f"Good {n}", 30 + n, added=1)
        self.trouble = lambda n: OSError() if "=0000001" in self.asked[-1].full_url and self.asked[-1].full_url.partition("=0000001")[2][0] in "45678" else None
        with mock.patch("builtins.print"):
            self.assertEqual(labels.run_pass(), (0, 0, False))
            self.assertEqual(labels.run_pass(), (3, 0, False))
        self.assertEqual([t[:3] for t in self.titles()], ["Bad"] * 5)

    def test_when_it_goes_on(self):
        with mock.patch("builtins.print"):
            for answer, wait in (((3, 1, True), None), ((0, 0, True), None), ((3, 1, False), labels.GO_ON_AFTER), ((0, 0, False), labels.A_DAY)):
                with mock.patch.object(labels, "run_pass", return_value=answer):
                    self.assertEqual(labels._turn(), wait, answer)
            with mock.patch.object(labels, "run_pass", side_effect=sqlite3.OperationalError("full")):
                self.assertEqual(labels._turn(), labels.A_DAY)
        with mock.patch.object(labels, "run_pass") as run, mock.patch.object(config, "METADATA_ONLINE", False):
            self.assertIsNone(labels._turn())
            run.assert_not_called()
        with mock.patch.object(labels, "threading") as threads, mock.patch.object(labels, "_trigger") as trigger:
            trigger.wait.side_effect = [None, SystemExit]
            with mock.patch.object(labels, "_turn", return_value=labels.GO_ON_AFTER), self.assertRaises(SystemExit):
                labels.start_background()
                threads.Thread.call_args.kwargs["target"]()
        self.assertEqual([c.args for c in trigger.wait.call_args_list], [(None,), (labels.GO_ON_AFTER,)])

    def test_an_answer_of_another_shape_ends_nothing(self):
        self.releases = {number(7): [release("1994", 1)], number(8): [release("1994", 2)]}
        self.album("First", 7, added=2)
        second = self.album("Second", 8, added=1)
        real = self.musicbrainz
        with mock.patch.object(metadata.urllib.request, "urlopen", lambda r, timeout=0: io.BytesIO(b"[1]") if number(7) in r.full_url else real(r)):
            with mock.patch("builtins.print") as said:
                self.assertEqual(labels.run_pass(), (1, 1, False))
        self.assertRegex(said.call_args.args[0], r"^  labels: no answer for album \d+ \(\w+\), asked again later$")  # its number, not its name
        self.assertEqual((self.names(second), self.titles()), (["Paper Moon Records"], ["First"]))

    def test_an_answer_that_breaks_off_is_that_albums_alone(self):
        self.releases[number(8)] = [release("1994", 2)]
        self.album("First", 7, added=2)
        self.album("Second", 8, added=1)
        for odd in (http.client.IncompleteRead(b"{"), http.client.BadStatusLine("?"), RecursionError()):
            self.c.execute("DELETE FROM u.album_labels")
            self.asked.clear()
            self.trouble = lambda n, odd=odd: odd if number(7) in self.asked[-1].full_url else None
            with mock.patch("builtins.print"):
                self.assertEqual(labels.run_pass(), (1, 1, False), repr(odd))
            self.assertEqual(self.titles(), ["First"])

    def test_a_full_disk_ends_the_pass(self):
        self.album("First", 7, added=2)
        self.album("Second", 8, added=1)
        with mock.patch.object(labels, "_store", side_effect=sqlite3.OperationalError("database or disk is full")), self.assertRaises(sqlite3.Error):
            labels.run_pass()
        self.assertEqual(len(self.asked), 1, "no request after request whose answer cannot be kept")

    def test_new_music_goes_first(self):
        self.album("Low Tide", 7)
        states = [True, True, False]
        with mock.patch.object(metadata, "state", lambda: {"running": self.assertEqual(self.asked, []) or states.pop(0)}):
            labels.run_pass()
        self.assertEqual(states, [])
        self.assertEqual(len(self.asked), 1)

    def test_it_follows_a_renamed_album(self):
        labels._store("old", number(7), [{"id": number(1), "name": NAMES[1]}], "1994")
        labels._store("empty", number(9), [], "")
        userdata.move_album_keys(self.c, {"old": {"new"}, "empty": {"other"}})
        self.assertEqual([r[0] for r in self.c.execute("SELECT album_key FROM u.album_labels")], ["new"])

    def with_labels(self, title, n, *names):
        key = self.album(title, n)
        labels._store(key, number(n), [{"id": number(100 + i), "name": name} for i, name in enumerate(names)], "1994")
        return self.c.execute("SELECT id FROM albums WHERE key = ?", (key,)).fetchone()["id"]

    def test_the_list_with_its_albums(self):
        low = self.with_labels("Low Tide", 1, "Harbour Tapes")
        high = self.with_labels("High Tide", 2, "Paper Moon Records", "Harbour Tapes")
        self.with_labels("Without", 3)
        self.album("Not asked yet", 4)
        self.assertEqual(
            labels.listing(),
            [
                {"id": "harbour tapes", "name": "Harbour Tapes", "count": 2, "albums": [low, high]},
                {"id": "paper moon", "name": "Paper Moon Records", "count": 1, "albums": [high]},
            ],
        )
        self.assertEqual(labels.named(high), [{"id": "paper moon", "name": "Paper Moon Records"}, {"id": "harbour tapes", "name": "Harbour Tapes"}])
        with mock.patch.object(scanner, "arriving_album_ids", lambda: set()):
            self.assertEqual(database.get_album(low)["labels"], [{"id": "harbour tapes", "name": "Harbour Tapes"}])

    def test_the_same_name_written_in_other_ways_is_one(self):
        for n, name in enumerate(("Fjäril", "FJARIL", "Fjäril", "Fjäril Records", "fjäril  recordings", "Fjäril France", "Fjäril Music"), 1):
            self.with_labels(f"Album {n}", n, name)
        self.assertEqual([(x["name"], x["count"]) for x in labels.listing()], [("Fjäril", 5), ("Fjäril France", 1), ("Fjäril Music", 1)])
        self.with_labels("Both", 9, "Fjäril", "Fjäril Records")
        self.assertEqual(labels.listing()[0]["count"], 6, "an album counts once")
        self.assertEqual([labels.one(n) for n in ("Records", "[Records]", "***", "Ada.records", "Ada-Recordings", "Lost Records Club")],
                         ["records", "[records]", "***", "ada", "ada", "lost records club"])  # fmt: skip

    def test_an_album_matched_with_another_one_has_no_label_until_that_is_asked(self):
        low = self.with_labels("Low Tide", 1, "Harbour Tapes")
        metadata.store("Folder\x1fLow Tide", {"status": "found", "mbid": number(2)})
        self.assertEqual((labels.listing(), labels.named(low)), ([], []))

    def test_only_what_is_the_same_name_is_one(self):
        for a, b in (("Édition Été", "edition ete"), ("Polydor Records", "POLYDOR"), ("Bjørk  Tapes", "bjørk tapes")):
            self.assertEqual(labels.one(a), labels.one(b))
        for a, b in (("ばら", "はら"), ("ガ", "カ"), ("Мой", "Мои"), ("क्ल", "कल"), ("Virgin France", "Virgin")):
            self.assertNotEqual(labels.one(a), labels.one(b))
        self.assertEqual(labels.one("ビクター"), "ビクター")

    def test_a_set_has_the_labels_of_its_discs_or_its_own(self):
        box = self.with_labels("Box", 1)
        for n, name in ((3, "Paper Moon"), (2, "Harbour Tapes")):  # the second disc was matched first
            disc = self.with_labels(f"Disc {n}", n, name)
            self.c.execute(
                "INSERT INTO set_discs"
                " (disc_key, album_key, album_id, position, name, title, artist, year, genre, folder, track_count, duration, format, added_at)"
                " SELECT key, 'Folder\x1fBox', id, ?, '', title, artist, 0, '', folder, 1, 1, '', 1 FROM albums WHERE id = ?",
                (n, disc),
            )
            self.c.execute("DELETE FROM albums WHERE id = ?", (disc,))
        self.c.commit()
        self.assertEqual([(x["name"], x["albums"]) for x in labels.listing()], [("Harbour Tapes", [box]), ("Paper Moon", [box])])
        self.assertEqual([x["name"] for x in labels.named(box)], ["Harbour Tapes", "Paper Moon"])
        self.c.execute("DELETE FROM u.album_labels WHERE album_key = 'Folder\x1fDisc 3'")
        self.assertIn("Disc 3", self.titles(), "a disc is asked for as an album is")
        labels._store("Folder\x1fBox", number(1), [{"id": number(9), "name": "Lantern Editions"}], "2001")
        self.assertEqual([(x["name"], x["albums"]) for x in labels.listing()], [("Lantern Editions", [box])])


if __name__ == "__main__":
    unittest.main()
