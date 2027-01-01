"""An album's track titles from MusicBrainz, by hand: which track is which, shown everywhere, undone at will, and never lost or written into a file."""

import http.client
import json
import re
import unicodedata
import unittest
import urllib.error
from pathlib import Path
from unittest import mock

from server import albumsets, config, database, history, libstats, listenstats, metadata, player, playlists, scanner, spelling, tracktitles, userdata
from tests import test_moved
from tests.test_albumedits import TIDE, EditsCase

SERVER = Path(__file__).resolve().parent.parent / "server"
GROUP, OTHER = "11111111-0000-0000-0000-000000000000", "22222222-0000-0000-0000-000000000000"


def mbid(name):
    """ "e1" as a number of MusicBrainz, and back."""
    h = name.encode().hex().zfill(32)
    return f"{h[:8]}-{h[8:12]}-{h[12:16]}-{h[16:20]}-{h[20:]}"


def named(number):
    return bytes.fromhex(number.replace("-", "")).lstrip(b"\0").decode()


def edition(i, tracks, date="2001-02-03", country="Japan", kind="CD", group=GROUP):
    """`tracks`: for each disc its [(title, seconds)], or one such list."""
    discs = tracks if isinstance(tracks[0], list) else [tracks]
    return {
        "id": mbid(i), "date": date, "release-events": [{"area": {"name": country}}], "release-group": {"id": group}, "track-count": sum(map(len, discs)),
        "media": [
            {"position": n, "format": kind, "tracks": [{"position": p, "title": t, "length": s and int(s * 1000)} for p, (t, s) in enumerate(d, 1)]}
            for n, d in enumerate(discs, 1)
        ],
    }  # fmt: skip


def track(title, seconds, no=1, disc=0, i=0):
    return {"id": i or no, "title": title, "duration": seconds, "track_no": no, "disc_no": disc}


class PairTest(unittest.TestCase):
    """Which of their tracks is which of ours."""

    def titles(self, ours, tracks):
        return [t and t["title"] for t in tracktitles.pair(ours, tracktitles._edition(edition("e", tracks))["tracks"])]

    def test_by_disc_and_number(self):
        ours = [track("x", 100, 1, 1), track("x", 200, 2, 1), track("x", 300, 1, 2)]
        self.assertEqual(self.titles(ours, [[("A", 100), ("B", 200)], [("C", 301)]]), ["A", "B", "C"])

    def test_in_their_order_when_the_numbers_say_nothing(self):
        """Two discs that are numbered through, or no numbers at all."""
        ours = [track("x", 100, 1), track("x", 200, 2), track("x", 300, 3)]
        self.assertEqual(self.titles(ours, [[("A", 100), ("B", 200)], [("C", 300)]]), ["A", "B", "C"])
        ours = [track("x", s, 0, i=n) for n, s in enumerate((100, 200, 300), 1)]
        self.assertEqual(self.titles(ours, [("A", 100), ("B", 200), ("C", 300)]), ["A", "B", "C"])

    def test_by_length_when_others_stand_in_between(self):
        ours = [track("x", s, n) for n, s in enumerate((100, 200, 300, 400), 1)]
        self.assertEqual(self.titles(ours, [("A", 100), ("New", 55), ("B", 200), ("C", 300), ("D", 402)]), ["A", "B", "C", "D"])
        self.assertEqual(self.titles(ours, [("A", 100), ("New", 55), ("Other", 250), ("C", 300), ("D", 400)]), ["A", None, "C", "D"])

    def test_without_lengths_by_number(self):
        ours = [track("x", 100, 1), track("x", 200, 2), track("x", 300, 4)]
        self.assertEqual(self.titles(ours, [("A", None), ("B", None), ("C", None), ("D", None)]), ["A", "B", "D"])


class ChoicesTest(unittest.TestCase):
    ours = (track("Track 1", 100, 1), track("Track 2", 200, 2), track("Three", 300, 3))

    def choices(self, *releases):
        return tracktitles._choices(list(self.ours), list(releases))

    def test_the_same_titles_are_one_line(self):
        a = [("One", 100), ("Two", 200), ("Three", 300)]
        silent = [(t, None) for t, _ in a]
        first, other = self.choices(edition("e0", silent, "1998"), edition("e1", a, "2021"), edition("e2", [("いち", 100), ("に", 200), ("さん", 340)], ""))
        self.assertEqual((named(first["id"]), first["editions"], first["from"], first["to"], first["country"]), ("e1", 2, 1998, 2021, ""))
        self.assertEqual((first["fits"], first["changes"], first["track_count"], first["first"]), (3, 2, 3, ["One", "Two", "Three"]))
        self.assertEqual([t["same"] for t in first["titles"]], [False, False, True])
        self.assertEqual((other["editions"], other["from"], other["country"], other["format"], other["fits"]), (1, 0, "Japan", "CD", 2))
        self.assertEqual([t["fits"] for t in other["titles"]], [True, True, False])

    def test_signs_written_in_two_ways_are_no_other_title(self):
        ways = [[("Don\u2019t", 100), ("B", 200), ("C", 300)], [("Don't", 100), ("B", 200), ("C", 300)], [("Don't", 100), ("B", 200), ("C", 300)]]
        found = self.choices(*(edition(f"e{i}", w, country="[Worldwide]") for i, w in enumerate(ways)))
        self.assertEqual([(c["editions"], c["first"][0]) for c in found], [(3, "Don't")], "as most of them write it")
        self.assertEqual(self.choices(edition("e", ways[0], country="[Worldwide]"))[0]["country"], "Worldwide")

    def test_the_best_first_and_those_without_lengths_last(self):
        silent = edition("silent", [("A", None), ("B", None), ("C", None)])
        poor = edition("poor", [("A", 10), ("Bb", 200), ("C", 30)])
        good = edition("good", [("A", 100), ("B", 200), ("C2", 300)])
        found = self.choices(silent, poor, good)
        self.assertEqual([(named(c["id"]), c["fits"]) for c in found], [("good", 3), ("poor", 1), ("silent", None)])
        self.assertEqual({t["fits"] for t in found[2]["titles"]}, {None})

    def test_many_editions_are_not_all_compared_by_length(self):
        shifted = [edition(f"e{i}", [(f"Before {i}", 50), ("A", 100), ("B", 200), ("C", 300)]) for i in range(5)]
        with mock.patch.object(tracktitles, "MAX_COMPARED_ALL", 24):
            self.assertEqual([c["fits"] for c in self.choices(*shifted)], [3, 3, 0, 0, 0])

    def test_an_answer_that_is_something_else(self):
        strange = [
            {}, {"id": 5}, {"id": mbid("a"), "media": "x"}, {**edition("x", [("A", 100)]), "id": "x" * 900},
            {**edition("x", [("A", 100)]), "id": "\ud800" * 36},
            {"id": mbid("b"), "media": [None, {"tracks": [None, {"title": 7}]}]},
            {**edition("c", [("A\u2028\x00\ud800b" + "c" * 900, 100), ("B", 200), ("C", 300)]), "date": None, "release-events": [{"area": "x"}]},
            {**edition("d", [("A", 100)]), "date": "٢٠٠١", "release-events": None},
            edition("many", [("x", 1)] * (tracktitles.MAX_TRACKS + 1)),
        ]  # fmt: skip
        found = self.choices(*strange)
        self.assertEqual([named(c["id"]) for c in found], ["c", "d"])
        self.assertEqual(len(found[0]["titles"][0]["new"]), tracktitles.MAX_TEXT)
        self.assertTrue(found[0]["titles"][0]["new"].startswith("A bc"))
        self.assertEqual(found[1]["from"], 0)
        json.dumps(found, ensure_ascii=False).encode()  # as it is sent: half a sign would end it


class TitlesCase(EditsCase):
    def setUp(self):
        super().setUp()
        tracktitles._found.clear()
        tracktitles._before.clear()
        self.addCleanup(tracktitles._found.clear)
        self.addCleanup(tracktitles._before.clear)
        config.METADATA_ONLINE = True
        self.album = self.id(TIDE)
        self.ours = database.query("SELECT id, title, duration FROM tracks WHERE album_id = ? ORDER BY track_no", (self.album,))
        self.news = [f"New {n}" for n in range(1, len(self.ours) + 1)]
        self.edition = edition("e1", [(n, t["duration"]) for n, t in zip(self.news, self.ours, strict=True)])
        self.asked = []

    def find(self, *answers, **words):
        """`answers`: what MusicBrainz says, one after the other; an error is raised."""
        left = list(answers or [{"releases": [self.edition]}] * 2)

        def http_json(url, **_):
            self.asked.append(url)
            a = left.pop(0)
            if isinstance(a, Exception):
                raise a
            return a

        with mock.patch.object(metadata, "http_json", http_json):
            return tracktitles.find(self.album, **words)["editions"]

    def keep(self, which=None):
        self.find()
        tracktitles.save(self.album, {"edition": mbid("e1"), "tracks": [t["id"] for t in self.ours][:which]})

    def titles(self):
        return [t["title"] for t in database.get_album(self.album)["tracks"]]


class FindTest(TitlesCase):
    def test_a_matched_album_is_one_request(self):
        metadata.store(self.key(self.album), {"status": "found", "mbid": GROUP})
        self.assertEqual(len(self.find()), 1)
        self.assertEqual(len(self.asked), 1)
        self.assertIn(f"release-group={GROUP}", self.asked[0])

    def test_an_album_with_many_editions_comes_in_parts(self):
        metadata.store(self.key(self.album), {"status": "found", "mbid": GROUP})
        parts = [{"releases": [{**self.edition, "id": mbid(f"p{i}"), "date": str(1990 + i)}], "release-count": 5} for i in range(4)]
        self.assertEqual(self.find(*parts)[0]["editions"], 3, "no more than three")
        self.assertEqual([re.search(r"offset=(\d+)", u)[1] for u in self.asked], ["0", "1", "2"])

    def test_else_it_is_searched_and_only_names_are_sent(self):
        """The group with an edition of as many tracks is looked at first, and no more than two."""
        n = len(self.ours)
        hits = [{"release-group": {"id": g}, "track-count": c} for g, c in ((OTHER, 99), (GROUP, n), ("33333333-0000-0000-0000-000000000000", 99))]
        self.find({"releases": [*hits, {"release-group": None}]}, {"releases": [self.edition]}, {"releases": []})
        self.assertEqual(len(self.asked), 3)
        self.assertIn(GROUP, self.asked[1])
        self.assertIn(OTHER, self.asked[2])
        path = database.query("SELECT path FROM tracks WHERE id = ?", (self.ours[0]["id"],))[0]["path"]
        for private in (path.split("/")[0].split(" - ")[0] + "/", ".flac", str(self.ours[0]["duration"])):
            self.assertNotIn(private, " ".join(self.asked))

    def test_other_words(self):
        metadata.store(self.key(self.album), {"status": "found", "mbid": GROUP})
        self.find({"releases": []}, title='Blue "Night"', artist="Ada")
        self.assertEqual(len(self.asked), 1)
        self.assertIn("Blue+%5C%22Night%5C%22", self.asked[0])

    def test_when_it_cannot_be_asked(self):
        busy = urllib.error.HTTPError("u", 503, "busy", {}, None)
        for answer, why in ((busy, "busy"), (urllib.error.URLError("no route"), "offline"), (TimeoutError(), "offline"), (metadata.TooLong("x"), "busy"),
                            (http.client.IncompleteRead(b"{"), "busy"), (RecursionError(), "busy")):  # fmt: skip
            with self.assertRaises(tracktitles.TitlesError) as e:
                self.find(answer)
            self.assertEqual(e.exception.why, why)
        config.METADATA_ONLINE = False
        with self.assertRaises(tracktitles.TitlesError) as e:
            self.find()
        self.assertEqual((e.exception.why, len(self.asked)), ("off", 6))
        with self.assertRaises(KeyError):
            tracktitles.find(999999)

    def test_one_search_at_a_time(self):
        with mock.patch.object(tracktitles, "WAIT_SECONDS", 0.01), tracktitles._finding, self.assertRaises(tracktitles.TitlesError) as e:
            self.find()
        self.assertEqual((e.exception.why, self.asked), ("busy", []))


class DecisionsTest(TitlesCase):
    """What an answer, a request or a file may be short of."""

    def test_words_from_outside_of_another_shape_are_left_out(self):
        self.assertEqual(tracktitles._list(None, "x"), [])
        self.assertEqual(tracktitles._list({"x": "no"}, "x"), [])
        self.assertEqual([tracktitles._number(v) for v in (5, 0, True, "5", -1, 100_000_000)], [5, 0, 0, 0, 0, 0])
        with mock.patch.object(metadata, "http_json", return_value=["a list"]):
            self.assertEqual(tracktitles._ask("release"), {})
        self.assertEqual(tracktitles._edition(edition("e", [("A", 1)], date="98"))["year"], 0)

    def test_what_a_search_asks_for_by_the_artist(self):
        def asked(artist, *releases):
            with mock.patch.object(tracktitles, "_ask", return_value={"releases": list(releases)}) as ask:
                groups = tracktitles._search("Blue", artist, 2)
            return ask.call_args.kwargs["query"], groups

        self.assertEqual(asked("")[0], 'release:"Blue"')
        self.assertIn('artist:"Ada"', asked("Ada")[0])
        self.assertIn(f"arid:{metadata.VARIOUS_MBID}", asked("Various Artists")[0])
        self.assertEqual(asked("", {"release-group": {"id": "x"}}, {"release-group": {"id": GROUP}})[1], [GROUP])
        hits = [{"release-group": {"id": g}, "track-count": c} for g, c in ((OTHER, 9), (GROUP, 2), (GROUP, 9))]
        self.assertEqual(asked("", *hits)[1], [GROUP, OTHER], "one edition of as many tracks is enough")

    def test_tracks_are_not_called_as_long_or_compared_when_a_length_is_missing(self):
        ours, theirs = track("x", 0), {"length": 100}
        self.assertIsNone(tracktitles._fits(ours, theirs))
        ours = [track("x", s, n) for n, s in enumerate((100, 200), 1)]
        longer = tracktitles._edition(edition("e", [("New", 55), ("A", 100), ("B", 200)]))["tracks"]
        self.assertEqual([t["title"] for t in tracktitles.pair(ours, longer)], ["A", "B"])
        self.assertEqual([t["title"] for t in tracktitles.pair(ours, longer, False)], ["New", "A"])
        with mock.patch.object(tracktitles, "MAX_COMPARED", 5):
            self.assertEqual([t["title"] for t in tracktitles.pair(ours, longer)], ["New", "A"])

    def test_a_line_for_a_track_with_nothing_of_its_own(self):
        bare = {"id": 1, "title": None, "duration": None, "track_no": 1, "disc_no": 0}
        line = tracktitles._shown([bare], [tracktitles._edition(edition("e", [("", 1), ("B", 1)]))])
        self.assertEqual({k: line["titles"][0][k] for k in ("old", "duration", "same", "disc")}, {"old": "", "duration": 0, "same": True, "disc": 1})
        self.assertEqual((line["first"], line["changes"]), (["B"], 0))

    def test_no_more_lines_than_are_shown_and_none_that_would_change_nothing(self):
        ours = [track("x", 100)]
        many = [edition(f"e{i}", [(f"T{i}", 100)]) for i in range(5)]
        with mock.patch.object(tracktitles, "MAX_SHOWN", 3):
            self.assertEqual(len(tracktitles._choices(ours, many)), 3)
        self.assertEqual(tracktitles._choices(ours, [edition("e", [("", 100), ("B", 2)])]), [])

    def test_when_the_album_is_not_searched_for(self):
        self.assertEqual(self.find({"releases": []}, artist="Ada"), [])
        self.assertEqual(self.asked, [], "an artist typed and no title")
        with mock.patch.object(tracktitles, "MAX_TRACKS", 1), self.assertRaisesRegex(tracktitles.TitlesError, "too many"):
            self.find()

    def test_a_match_that_was_not_found_or_has_no_number_is_not_asked_for(self):
        for info in ({"status": "unsure", "mbid": GROUP}, {"status": "found", "mbid": "not one"}, {"status": "found"}):
            metadata.store(self.key(self.album), info)
            self.asked.clear()
            self.find({"releases": []})
            self.assertEqual(len(self.asked), 1, info)
            self.assertIn("query=", self.asked[0])

    def test_an_album_that_has_no_tracks_any_more(self):
        with self.assertRaises(KeyError):
            tracktitles.save(999999, {"files": True})

    def test_tracks_are_named_by_numbers_and_not_too_many(self):
        with mock.patch.object(tracktitles, "MAX_TRACKS", 2):
            for bad in (None, "1", [1, 2, 3], [True], ["1"]):
                with self.assertRaises(tracktitles.TitlesError, msg=bad):
                    tracktitles._ids(bad)
            self.assertEqual(tracktitles._ids([1, 2]), {1, 2})

    def test_a_title_that_is_the_files_own_is_not_kept_and_others_edits_are_left(self):
        other = database.query("SELECT path FROM tracks WHERE album_id != ? LIMIT 1", (self.album,))[0]["path"]
        database.conn().execute("INSERT INTO u.track_edits VALUES (?, 'Mine', 'e', 1)", (other,))
        database.conn().commit()
        own = [t["title"] for t in self.ours]
        self.edition = edition("e1", [(n, t["duration"]) for n, t in zip([own[0], *self.news[1:]], self.ours, strict=True)])
        self.keep()
        self.assertEqual(database.query("SELECT COUNT(*) AS n FROM u.track_edits")[0]["n"], len(own))
        tracktitles.save(self.album, {"files": [999999]})
        self.assertEqual(self.titles(), [own[0], *self.news[1:]], "none of this album's")
        tracktitles.save(self.album, {"files": True})
        self.assertEqual(database.query("SELECT track_path FROM u.track_edits"), [{"track_path": other}])

    def test_a_track_the_edition_does_not_name_keeps_its_own(self):
        own = [t["title"] for t in self.ours]
        self.edition = edition("e1", [(n, t["duration"]) for n, t in zip(["", *self.news[1:]], self.ours, strict=True)])
        self.find()
        with self.assertRaisesRegex(tracktitles.TitlesError, "nothing to change"):
            tracktitles.save(self.album, {"edition": mbid("e1"), "tracks": [self.ours[0]["id"]]})
        database.conn().execute("UPDATE tracks SET title = '' WHERE id = ?", (self.ours[0]["id"],))
        database.conn().commit()
        tracktitles.save(self.album, {"files": True})
        self.assertEqual(self.titles()[1:], own[1:])

    def test_the_titles_of_a_set_are_regrouped_with_its_discs(self):
        discs = [{"id": self.id("ORBITS: First Light")}, {"id": self.album}]
        self.album = albumsets.save({"title": "Orbits", "discs": discs})
        self.ours = database.query("SELECT id, title, duration FROM tracks WHERE album_id = ? ORDER BY album_disc, track_no", (self.album,))
        self.news = [f"New {n}" for n in range(1, len(self.ours) + 1)]
        self.edition = edition("e1", [(n, t["duration"]) for n, t in zip(self.news, self.ours, strict=True)])
        self.keep()
        self.assertEqual(self.titles(), self.news)


class KeepTest(TitlesCase):
    def test_kept_over_a_scan_and_back(self):
        old, tags = self.titles(), database.query("SELECT path, title FROM tracks ORDER BY id")
        data, key = self.rows(), self.key(self.album)
        version = player.player.version if player.player else None
        turn = scanner.grouping_count()
        self.keep()
        self.assertGreater(scanner.grouping_count(), turn, "open pages and other clients are told (server/news.py)")
        self.assertEqual(self.titles(), self.news)
        self.assertEqual(database.get_album(self.album)["titles_edited"], len(old))
        scanner.rebuild_albums()
        self.assertEqual(self.titles(), self.news)
        self.assertEqual(database.query("SELECT path, title FROM tracks ORDER BY id"), tags, "the tags stay as read")
        self.assertEqual((self.rows(), self.key(self.album)), (data, key), "nothing else the owner has is touched")
        tracktitles.save(self.album, {"files": [self.ours[0]["id"]]})
        self.assertEqual(self.titles(), [old[0], *self.news[1:]])
        tracktitles.save(self.album, {"files": True})
        self.assertEqual(self.titles(), old)
        self.assertEqual(database.query("SELECT * FROM u.track_edits"), [])
        self.assertEqual(version, player.player.version if player.player else None)

    def test_undo_is_what_was_before(self):
        old = self.titles()
        self.keep(1)
        self.keep()
        tracktitles.save(self.album, {"undo": True})
        self.assertEqual(self.titles(), [self.news[0], *old[1:]])
        with self.assertRaises(tracktitles.TitlesError):
            tracktitles.save(self.album, {"undo": True})

    def test_only_what_was_shown_can_be_kept(self):
        """The titles are the server's own answer: a client names tracks, never a title."""
        ids = [t["id"] for t in self.ours]
        other = database.query("SELECT id FROM tracks WHERE album_id != ?", (self.album,))[0]["id"]
        with self.assertRaises(tracktitles.TitlesError) as e:
            tracktitles.save(self.album, {"edition": mbid("e1"), "tracks": ids})
        self.assertEqual(e.exception.why, "old")
        self.find()
        for body in ({"edition": mbid("e1")}, {"edition": mbid("e1"), "tracks": []}, {"edition": mbid("e1"), "tracks": [other]},
                     {"edition": mbid("e1"), "tracks": [True]},
                     {"edition": [mbid("e1")], "tracks": ids}, {"edition": mbid("e2"), "tracks": ids}, {"files": "x"}):  # fmt: skip
            with self.assertRaises(tracktitles.TitlesError, msg=body):
                tracktitles.save(self.album, body)
        tracktitles._found[self.album]["at"] -= tracktitles.KEEP_SECONDS
        with self.assertRaises(tracktitles.TitlesError):
            tracktitles.save(self.album, {"edition": mbid("e1"), "tracks": ids})
        self.assertEqual(database.query("SELECT * FROM u.track_edits"), [])

    def test_files_that_took_each_others_names_meanwhile(self):
        """A track's id stays with the name, so the titles that were looked at are another song's."""
        a, b = (t["id"] for t in self.ours[:2])
        old = self.titles()

        def swap():
            c = database.conn()
            (ta, da), (tb, db) = (tuple(c.execute("SELECT title, duration FROM tracks WHERE id = ?", (i,)).fetchone()) for i in (a, b))
            c.execute("UPDATE tracks SET title = ?, duration = ? WHERE id = ?", (tb, db + 1, a))
            c.execute("UPDATE tracks SET title = ?, duration = ? WHERE id = ?", (ta, da + 2, b))
            c.commit()

        self.find()
        swap()
        with self.assertRaises(tracktitles.TitlesError) as e:
            tracktitles.save(self.album, {"edition": mbid("e1"), "tracks": [a]})
        self.assertEqual(e.exception.why, "old")
        self.keep()
        tracktitles.save(self.album, {"files": True})
        swap()
        scanner.rebuild_albums()
        tracktitles.save(self.album, {"undo": True})
        self.assertEqual(self.titles()[:2], old[:2])
        self.assertEqual(self.titles()[2:], self.news[2:])

    def test_the_files_say_the_same_later(self):
        self.keep()
        c = database.conn()
        c.execute("UPDATE tracks SET title = ? WHERE id = ?", (self.news[0], self.ours[0]["id"]))
        c.commit()
        scanner.rebuild_albums()
        self.assertEqual(database.get_album(self.album)["titles_edited"], len(self.ours) - 1)

    def test_shown_everywhere(self):
        i, old = self.ours[0]["id"], self.ours[0]["title"]
        userdata.set_like("track", i, True)
        before = history.open_listen(i, 0, "r")
        history.update_listen(before, 300, 300, True, "finished")
        userdata.record_play(i, "r")
        self.keep()
        new = self.news[0]
        self.assertEqual([t["id"] for t in database.search_tracks(new)], [i])
        self.assertNotIn(i, [t["id"] for t in database.search_tracks(old)])
        self.assertEqual(database.get_track(i)["title"], new)
        self.assertEqual(database.get_tracks([i])[i]["title"], new)
        self.assertEqual(userdata.liked_tracks()[0]["title"], new)
        self.assertEqual(history.get(before)["title"], new, "an earlier listen too")
        self.assertEqual(userdata.stats()["top_tracks"][0]["title"], new)
        self.assertEqual(userdata.stats()["recent"][0]["title"], new)
        self.assertIn(new, json.dumps(database.catalog()))
        self.assertEqual(listenstats._rows(0)[0]["title"], new)
        self.assertEqual(next(t for t in database.list_tracks("title")["tracks"] if t["id"] == i)["title"], new)
        made = playlists.create({"name": "Some", "track_ids": [i]})
        self.assertEqual(playlists.get(made["id"])["items"][0]["title"], new)
        c = database.conn()
        c.execute("UPDATE tracks SET duration = 99999 WHERE id = ?", (i,))
        self.assertEqual(libstats.library_stats()["longest_track"]["title"], new)

    def test_every_query_reads_the_title_that_is_shown(self):
        """`t.title` is the file's tag. Who compares files reads it; who shows a track reads database.TITLE. (In podcasts.py it is a line of
        a playlist.)"""
        compares = {"albumsets.py": 1, "database.py": 1, "otherserver.py": 2, "podcasts.py": 2, "tracktitles.py": 2}
        found = {f.name: n for f in sorted(SERVER.glob("*.py")) if (n := len(re.findall(r"\bt\.title\b", f.read_text(encoding="utf-8"))))}
        self.assertEqual(found, compares)


class FilesMoveTest(test_moved.MovedTest):
    """What was kept goes along with files that have another name."""

    def keep(self, path, title):
        with database.lock():
            database.conn().execute("INSERT INTO u.track_edits VALUES (?, ?, 'e', 1)", (path, title))
            database.conn().commit()
        scanner.rebuild_albums()

    def shown(self):
        return dict(database.conn().execute(f"SELECT path, {database.TITLE} FROM tracks t").fetchall())

    def test_a_renamed_folder_and_a_renamed_file(self):
        self.album("Ada - Orbits")
        self.scan()
        self.keep("Ada - Orbits/02.flac", "Glass Houses")
        (self.music / "Ada - Orbits").rename(self.music / "Orbits by Ada")
        self.scan()
        self.assertEqual(self.shown()["Orbits by Ada/02.flac"], "Glass Houses")
        (self.music / "Orbits by Ada/02.flac").rename(self.music / "Orbits by Ada/2.flac")
        self.scan()
        self.assertEqual(self.shown()["Orbits by Ada/2.flac"], "Glass Houses")
        self.assertEqual(database.search_tracks("houses")[0]["title"], "Glass Houses")

    def test_a_file_deleted_and_the_next_one_called_as_it_was(self):
        """The title was of the song that is gone, not of the name."""
        self.album("Ada - Orbits")
        self.scan()
        self.keep("Ada - Orbits/02.flac", "Glass Houses")
        (self.music / "Ada - Orbits/02.flac").unlink()
        (self.music / "Ada - Orbits/03.flac").rename(self.music / "Ada - Orbits/02.flac")
        self.scan()
        self.assertEqual(self.shown()["Ada - Orbits/02.flac"], "Moon")
        self.assertEqual(database.search_tracks("houses"), [])

    def test_accents_spelled_another_way(self):
        """A backup from another system."""
        self.album("Ada - \u00c9t\u00e9")
        self.scan()
        path = next(p for p in self.shown() if p.endswith("02.flac"))
        other = unicodedata.normalize("NFD" if path == unicodedata.normalize("NFC", path) else "NFC", path)
        self.keep(other, "Glass Houses")
        self.assertEqual(self.shown()[path], "Glass")
        self.assertTrue(spelling.follow_files(), "the albums are grouped again")
        scanner.rebuild_albums()
        self.assertEqual(self.shown()[path], "Glass Houses")


for name in [n for n in dir(test_moved.MovedTest) if n.startswith("test_")]:  # those of test_moved run there
    setattr(FilesMoveTest, name, None)


if __name__ == "__main__":
    unittest.main()
