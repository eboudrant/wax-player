"""Sets: albums the owner groups into one multi-disc album, taken apart without losing anything, across rescans."""

import http.server
import json
import random
import tempfile
import threading
import unittest
import urllib.error
import urllib.request
from collections import Counter
from pathlib import Path
from unittest import mock

from server import (
    albumedits,
    albumsets,
    boxsets,
    config,
    covers,
    database,
    duplicates,
    history,
    libraries,
    libstats,
    listenstats,
    loudness,
    renderers,
    scanner,
    userdata,
)
from server.handler import Handler

# folder, album title, artist, year, songs
BOX = "Ada Reyes - Orbits (2020) [FLAC]"
LIBRARY = [
    (f"{BOX}/CD1", "ORBITS: First Light", "Ada Reyes", 2020, ["Dawn", "Glass"]),
    (f"{BOX}/CD2", "ORBITS: Low Tide", "Ada Reyes", 2020, ["Ebb", "Salt", "Moon"]),
    (f"{BOX}/CD3", "ORBITS: Remixes", "Ada Reyes", 2020, ["Dawn (Night Mix)", "Ebb (Dub)"]),
    ("Singles/Kite - Paper/Part 1", "Paper Part 1", "Kite", 1996, ["Fold", "Cut"]),
    ("Singles/Kite - Paper/Part 2", "Paper Part 2", "Kite", 1996, ["Glue", "Tape"]),
    ("Mira/Harbour, Volume 1", "Harbour, Volume 1", "Mira", 2001, ["Pier", "Rope"]),
    ("Mira/Harbour, Volume 2", "Harbour, Volume 2", "Mira", 2003, ["Crane", "Gull"]),
    ("Mira/Harbour, Volume 2 (copy)", "Harbour, Volume 2", "Mira", 2003, ["Crane", "Gull"]),
    ("Copies/CD1", "One name", "Nobody", 2000, ["Same", "Song"]),
    ("Copies/CD2", "Another name", "Nobody", 2000, ["Same", "Song"]),
]


def add_album(folder, title, artist, year, songs):
    c = database.conn()
    for n, song in enumerate(songs, 1):
        c.execute(
            "INSERT INTO tracks (path, folder, mtime, size, title, artist, album, album_artist, track_no, year, duration, codec, sample_rate, bits)"
            " VALUES (?, ?, 1, 1000, ?, ?, ?, ?, ?, ?, 200, 'flac', 44100, 16)",
            (f"{folder}/{n:02d}.flac", folder, song, artist, title, artist, n, year),
        )
    c.commit()


class SetsCase(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.root = Path(self.tmp.name)
        self.saved = (renderers.SETTINGS_FILE, config.ART_DIR)
        renderers.SETTINGS_FILE, config.ART_DIR = self.root / "settings.json", self.root / "art"
        config.ART_DIR.mkdir()
        database.connect(self.root / "library.db", self.root / "user.db")
        albumsets.forget()
        for a in LIBRARY:
            add_album(*a)
        scanner.rebuild_albums()

    def tearDown(self):
        renderers.SETTINGS_FILE, config.ART_DIR = self.saved
        self.tmp.cleanup()

    def albums(self):
        return {a["title"]: a for a in database.list_albums()}

    def id(self, title):
        return self.albums()[title]["id"]

    def track(self, song):
        return database.query("SELECT id FROM tracks WHERE title = ?", (song,))[0]["id"]

    def group(self, titles=("ORBITS: First Light", "ORBITS: Low Tide", "ORBITS: Remixes"), **fields):
        discs = [{"id": self.id(t), "name": t.replace("ORBITS: ", "")} for t in titles]
        return albumsets.save({"title": "Orbits", "artist": "Ada Reyes", "year": 2020, "discs": discs, **fields})

    def user_rows(self):
        """Everything the owner's data says about albums, whatever the order."""
        tables = ("album_tags", "likes", "album_covers", "album_info", "album_discogs", "album_loudness", "plays", "listens")
        return {t: sorted(map(repr, (tuple(r) for r in database.conn().execute(f"SELECT * FROM u.{t}")))) for t in tables}


class GroupingTest(SetsCase):
    def test_one_album_with_discs(self):
        before = len(self.albums())
        album = database.get_album(self.group())
        self.assertEqual(len(self.albums()), before - 2)
        self.assertEqual((album["title"], album["artist"], album["year"], album["track_count"]), ("Orbits", "Ada Reyes", 2020, 7))
        self.assertEqual([(t["disc_no"], t["disc_title"], t["title"]) for t in album["tracks"]][:3],
                         [(1, "First Light", "Dawn"), (1, "First Light", "Glass"), (2, "Low Tide", "Ebb")])  # fmt: skip
        self.assertTrue(album["set"])
        self.assertEqual(album["folder"], BOX, "the folder that holds the discs and nothing else")
        self.assertNotIn("paths", album)
        listed = self.albums()["Orbits"]
        self.assertEqual((listed["discs"], listed["disc_names"]), (3, [[1, "First Light"], [2, "Low Tide"], [3, "Remixes"]]))
        self.assertNotIn("key", listed)

    def test_the_order_is_the_owners(self):
        album = database.get_album(self.group(("ORBITS: Remixes", "ORBITS: First Light")))
        self.assertEqual([t["title"] for t in album["tracks"]], ["Dawn (Night Mix)", "Ebb (Dub)", "Dawn", "Glass"])
        self.assertIn("ORBITS: Low Tide", self.albums())

    def test_albums_of_several_folders(self):
        album = database.get_album(self.group(("ORBITS: First Light", "Harbour, Volume 1")))
        self.assertEqual(album["folder"], BOX)
        self.assertEqual(len(album["paths"]), 2, "the page shows both folders")

    def test_an_album_of_two_discs_takes_two_numbers(self):
        add_album("Long/CD1", "Long", "Ada Reyes", 2021, ["L1"])
        add_album("Long/CD2", "Long", "Ada Reyes", 2021, ["L2"])
        scanner.rebuild_albums()
        album = database.get_album(self.group(("ORBITS: First Light", "Long", "ORBITS: Remixes")))
        self.assertEqual([t["disc_no"] for t in album["tracks"]], [1, 1, 2, 3, 4, 4])

    def test_track_ids_stay(self):
        """The queue holds track ids: what plays is not touched."""
        ids = {r["path"]: r["id"] for r in database.query("SELECT id, path FROM tracks")}
        self.group()
        self.assertEqual(ids, {r["path"]: r["id"] for r in database.query("SELECT id, path FROM tracks")})

    def test_refused(self):
        one = {"id": self.id("ORBITS: First Light")}
        ok = {"title": "X", "artist": "Y", "discs": [one, {"id": self.id("Paper Part 1")}]}
        for body in ({**ok, "title": " "}, {**ok, "discs": [one]}, {**ok, "discs": [one, one]}, {**ok, "discs": [one, {"id": 9999}]},
                     {**ok, "discs": "no"}, {**ok, "discs": [one, 3]}, {**ok, "year": "soon"}, {**ok, "year": 20}):  # fmt: skip
            with self.assertRaises(albumsets.SetError):
                albumsets.save(body)
        made = albumsets.save(ok)
        with self.assertRaises(albumsets.SetError):
            albumsets.save({**ok, "discs": [{"id": made}, {"id": self.id("Paper Part 2")}]})  # a set in a set
        self.assertEqual(database.query("SELECT COUNT(*) AS n FROM u.album_sets")[0]["n"], 1)


class NothingLostTest(SetsCase):
    """Grouping, then ungrouping: the owner's data is what it was."""

    def setUp(self):
        super().setUp()
        light, tide = self.id("ORBITS: First Light"), self.id("ORBITS: Low Tide")
        userdata.set_album_tags(light, ["late night"])
        userdata.set_album_tags(tide, ["sea", "late night"])
        userdata.set_like("track", self.track("Dawn"), True)
        userdata.record_play(self.track("Dawn"), "r")
        userdata.record_play(self.track("Ebb"), "r")
        listen = history.open_listen(self.track("Salt"), 0, "r")
        history.update_listen(listen, 60, 60, False, "stopped")
        self.keys = {t: k for t, k in database.conn().execute("SELECT title, key FROM albums")}
        c = database.conn()
        for title, lufs in (("ORBITS: First Light", -14.5), ("ORBITS: Low Tide", -7.5)):
            key = self.keys[title]
            c.execute("INSERT INTO u.album_loudness VALUES (?, ?, 'r128', ?, 0)", (key, lufs, 2 if "First" in title else 3))
            c.execute("INSERT INTO u.album_info VALUES (?, 'found', ?, 1, '')", (key, json.dumps({"mbid": title})))
            c.execute("INSERT INTO u.album_discogs (album_key, kind, discogs_id, checked_at) VALUES (?, 'master', 7, 1)", (key,))
        c.execute("INSERT INTO u.album_covers (album_key, digest, source, chosen_at) VALUES (?, 'aaa', 'apple', 1)", (self.keys["ORBITS: Low Tide"],))
        c.execute("UPDATE albums SET art_hash = 'aaa' WHERE title = 'ORBITS: Low Tide'")
        c.execute("UPDATE albums SET art_hash = 'bbb', art_src = 'x.jpg', art_src_mtime = 5 WHERE title = 'ORBITS: First Light'")
        c.commit()

    def sid(self):
        return database.query("SELECT id FROM u.album_sets")[0]["id"]

    def test_there_and_back(self):
        data, albums = self.user_rows(), self.albums()
        self.group()
        albumsets.ungroup(self.sid())
        after = self.user_rows()
        set_key = albumsets.set_key(self.sid())
        for t in ("album_tags", "likes"):  # the set's own rows are kept for Undo
            after[t] = [r for r in after[t] if repr(set_key)[1:-1] not in r]
        self.assertEqual(after, data)
        back = self.albums()
        self.assertEqual(back, albums, "the same albums, with their ids and covers")

    def test_the_set_shows_what_its_discs_have(self):
        userdata.set_like("album", self.id("ORBITS: Low Tide"), True)
        album = database.get_album(self.group())
        self.assertEqual((album["tags"], album["liked"], album["plays"], album["listened"]), (["late night", "sea"], True, 2, 60))
        self.assertTrue(next(t for t in album["tracks"] if t["title"] == "Dawn")["liked"])
        self.assertEqual(history.resume_point(self.track("Salt")), 60)
        self.assertEqual(userdata.stats()["top_albums"][0] | {"art_hash": ""},
                         {"album": "Orbits", "plays": 2, "id": album["id"], "artist": "Ada Reyes", "art_hash": ""})  # fmt: skip
        self.assertEqual(userdata.stats()["totals"]["albums"], 1)

    def test_what_is_added_to_the_set_goes_to_its_discs(self):
        album_id = self.group()
        userdata.set_album_tags(album_id, ["late night", "sea", "box"])
        userdata.set_like("album", album_id, True)
        userdata.record_play(self.track("Dawn (Night Mix)"), "r")  # played as a part of the set
        albumsets.ungroup(self.sid())
        back = self.albums()
        self.assertEqual(back["ORBITS: First Light"]["tags"], ["box", "late night"], "not the tag of another disc")
        self.assertEqual(back["ORBITS: Remixes"]["tags"], ["box"])
        self.assertTrue(back["ORBITS: Remixes"]["liked"])
        self.assertEqual(back["ORBITS: Remixes"]["plays"], 1, "the play went to the disc it was on")

    def test_undo(self):
        album_id = self.group(cover=albumsets._ref(self.keys["ORBITS: Low Tide"]))
        userdata.set_album_tags(album_id, ["box"])
        shown = database.get_album(album_id)
        albumsets.ungroup(self.sid())
        again = database.get_album(albumsets.restore(self.sid()))
        for k in ("title", "artist", "year", "tags", "art_hash", "track_count", "plays"):
            self.assertEqual(again[k], shown[k], k)
        self.assertEqual(again["art_hash"], "aaa")
        with self.assertRaises(albumsets.SetError):
            albumsets.restore(self.sid())  # it is in use

    def test_undo_refused_when_a_disc_is_in_another_set(self):
        self.group()
        sid = self.sid()
        albumsets.ungroup(sid)
        self.group(("ORBITS: First Light", "Paper Part 1"))
        with self.assertRaises(albumsets.SetError):
            albumsets.restore(sid)

    def test_covers(self):
        album = database.get_album(self.group())
        self.assertEqual(album["art_hash"], "bbb", "the first disc that has one")
        self.assertEqual(album["disc_art"], {1: "bbb", 3 - 1: "aaa", 3: ""})
        for size in config.ART_SIZES:
            (config.ART_DIR / f"ccc-{size}.jpg").write_bytes(b"x")
        covers._store(albumsets.set_key(self.sid()), "ccc", "files")  # the owner picks another one on the set's page
        scanner.set_covers()
        self.assertEqual(self.albums()["Orbits"]["art_hash"], "ccc")
        covers.reset(album["id"])
        self.assertEqual(self.albums()["Orbits"]["art_hash"], "bbb")
        self.assertEqual([c["digest"] for c in covers._from_files(covers._album(album["id"]))], ["bbb", "aaa"])

    def test_loudness_stays_per_disc(self):
        dawn, ebb = self.track("Dawn"), self.track("Ebb")
        before = (database.home_key(dawn), database.home_key(ebb))
        self.group()
        self.assertEqual((database.home_key(dawn), database.home_key(ebb)), before, "what plays is the same to the levelling: no volume change")
        self.assertEqual(loudness.album_gain(before[0]), (0.5, "ready"))
        self.assertEqual(loudness.album_gain(before[1]), (-6.5, "ready"))
        self.assertNotIn(albumsets.set_key(self.sid()), loudness._todo())
        self.assertIn(self.keys["ORBITS: Remixes"], loudness._todo())

    def test_statistics(self):
        self.group()
        for song in ("Dawn", "Glass"):
            history.update_listen(history.open_listen(self.track(song), 0, "r"), 200, 200, True, "finished")
        add_album("Third", "Third", "Z", 2000, ["a", "b", "c"])
        scanner.rebuild_albums()
        for song in ("Ebb", "Salt", "Moon"):
            history.update_listen(history.open_listen(self.track(song), 0, "r"), 200, 200, True, "finished")
        s = listenstats.listening_stats()
        self.assertEqual(s["full_albums"], 1, "a whole disc is an album played start to finish")
        self.assertEqual(s["library"]["albums"], 1)
        self.assertEqual(s["library"]["albums_total"], len(database.list_albums()))
        self.assertEqual(libstats.library_stats()["yours"]["never_played"], len(database.list_albums()) - 1)
        self.assertEqual(history.page()["items"][0]["album"], "ORBITS: Low Tide", "the history keeps the disc's own title")


class DiscImageTest(SetsCase):
    """Every disc folder has an image of its own: the album's cover is the first disc's, at every start."""

    def test_the_first_disc_wins(self):
        music = self.root / "music"
        names = ["Zinc", "Amber", "Coal", "Opal", "Jade", "Quartz"]  # in disc order, not in the alphabet's
        c = database.conn()
        for n, name in enumerate(names, 1):
            add_album(f"Stones/{name}", "Stones", "Ada Reyes", 2021, [f"{name} song"])
            c.execute("UPDATE tracks SET disc_no = ? WHERE folder = ?", (n, f"Stones/{name}"))
            (music / "Stones" / name).mkdir(parents=True)
            (music / "Stones" / name / "cover.jpg").write_bytes(b"x")
        c.commit()
        scanner.rebuild_albums()
        album = database.query("SELECT id, folder FROM albums WHERE title = 'Stones'")[0]
        self.assertEqual(len(database.get_album(album["id"])["tracks"]), 6)
        libs = libraries.single(music)
        self.assertEqual(scanner._art_source(libs, album), music / "Stones" / "Zinc" / "cover.jpg")
        (music / "Stones" / "Zinc" / "cover.jpg").unlink()
        self.assertEqual(scanner._art_source(libs, album), music / "Stones" / "Amber" / "cover.jpg", "the next disc with one")


class EditTest(SetsCase):
    def test_rename_reorder_take_out_add(self):
        album_id = self.group()
        userdata.set_album_tags(album_id, ["box"])
        d = albumsets.draft([album_id])
        self.assertEqual([x["name"] for x in d["discs"]], ["First Light", "Low Tide", "Remixes"])
        self.assertTrue(all(x["id"] is None for x in d["discs"]))
        one, two, three = d["discs"]
        changed = albumsets.save({"title": "Orbits II", "artist": "Ada Reyes", "year": 0, "discs": [{"ref": three["ref"], "name": "Mixes"}, one,
                                  {"id": self.id("Paper Part 1"), "name": "Paper"}]}, d["set"])  # fmt: skip
        self.assertEqual(changed, album_id, "the same album: its page and links stay")
        album = database.get_album(changed)
        self.assertEqual([n for _, n in self.albums()["Orbits II"]["disc_names"]], ["Mixes", "First Light", "Paper"])
        self.assertEqual(album["tags"], ["box"])
        self.assertEqual(self.albums()["ORBITS: Low Tide"]["tags"], ["box"], "out of the set with the tag given to it")
        self.assertEqual(two["title"], "ORBITS: Low Tide")

    def test_a_set_that_is_gone(self):
        for call in (lambda: albumsets.ungroup("0" * 32), lambda: albumsets.restore("0" * 32), lambda: self.group() and albumsets.save(
            {"title": "X", "discs": [{"id": self.id("Paper Part 1")}, {"id": self.id("Paper Part 2")}]}, "0" * 32)):  # fmt: skip
            with self.assertRaises(albumsets.SetError) as e:
                call()
            self.assertEqual(e.exception.status, 404)


class RescanTest(SetsCase):
    def test_rescans_and_a_rebuilt_library(self):
        album_id = self.group()
        scanner.rebuild_albums()
        self.assertEqual(self.id("Orbits"), album_id, "the same album id")
        (self.root / "library.db").rename(self.root / "old.db")
        database.connect(self.root / "library.db", self.root / "user.db")
        for a in LIBRARY:
            add_album(*a)
        scanner.rebuild_albums()
        self.assertEqual(self.albums()["Orbits"]["track_count"], 7)

    def test_a_disc_gone_keeps_its_place(self):
        self.group()
        c = database.conn()
        c.execute("DELETE FROM tracks WHERE folder = ?", (f"{BOX}/CD2",))
        c.commit()
        scanner.rebuild_albums()
        album = database.get_album(self.id("Orbits"))
        self.assertEqual((album["track_count"], album["missing_discs"]), (4, ["Low Tide"]))
        d = albumsets.draft([album["id"]])
        self.assertEqual([x["missing"] for x in d["discs"]], [False, True, False])
        albumsets.save({**d, "title": "Still Orbits"}, d["set"])  # changed meanwhile: the missing disc stays in
        add_album(*LIBRARY[1])
        scanner.rebuild_albums()
        self.assertEqual([n for _, n in self.albums()["Still Orbits"]["disc_names"]], ["First Light", "Low Tide", "Remixes"])

    def test_all_discs_gone_and_back(self):
        self.group()
        c = database.conn()
        c.execute("DELETE FROM tracks WHERE folder LIKE ?", (f"{BOX}%",))
        c.commit()
        scanner.rebuild_albums()
        self.assertNotIn("Orbits", self.albums())
        for a in LIBRARY[:3]:
            add_album(*a)
        scanner.rebuild_albums()
        self.assertEqual(self.albums()["Orbits"]["discs"], 3)

    def test_a_retagged_disc_stays(self):
        self.group()
        c = database.conn()
        c.execute("UPDATE tracks SET album = 'ORBITS: Lowest Tide' WHERE folder = ?", (f"{BOX}/CD2",))
        c.commit()
        scanner.rebuild_albums()
        self.assertEqual(self.albums()["Orbits"]["track_count"], 7)

    def test_a_new_disc_is_suggested_not_added(self):
        album_id = self.group()
        add_album(f"{BOX}/CD4", "ORBITS: Demos", "Ada Reyes", 2020, ["Demo"])
        scanner.rebuild_albums()
        self.assertEqual(self.albums()["Orbits"]["discs"], 3)
        s = next(s for s in albumsets.suggestions() if s["place"] == BOX)
        self.assertEqual((s["album"], s["title"], [d["title"] for d in s["discs"]]), (album_id, "Orbits", ["ORBITS: Demos"]))
        self.assertEqual([m["name"] for m in albumsets.draft([album_id])["more"]], ["Demos"])
        self.assertEqual(albumsets.suggestion_for(self.id("ORBITS: Demos"))["album"], album_id)

    def test_box_sets_and_duplicates_leave_it_alone(self):
        self.group(("Harbour, Volume 2", "Paper Part 1"), title="Harbour, Volume 2", artist="Mira")
        self.assertFalse([g for g in duplicates.find()["groups"] if g["title"] == "Harbour, Volume 2"])
        self.group()
        cands = boxsets.candidates()
        self.assertTrue(cands["Singles/Kite - Paper"]["grouped"])
        self.assertNotIn("Singles/Kite - Paper", boxsets.to_look_up(cands))


class SuggestionTest(SetsCase):
    def test_folders_not_titles(self):
        found = {s["place"]: s for s in albumsets.suggestions()}
        self.assertEqual(set(found), {BOX, "Singles/Kite - Paper"}, "not the volumes, not the copies")
        box = found[BOX]
        self.assertEqual((box["title"], box["artist"], box["year"], [d["name"] for d in box["discs"]]),
                         ("ORBITS", "Ada Reyes", 2020, ["First Light", "Low Tide", "Remixes"]))  # fmt: skip
        paper = found["Singles/Kite - Paper"]
        self.assertEqual((paper["title"], [d["name"] for d in paper["discs"]]), ("Paper", ["Part 1", "Part 2"]))

    def test_on_the_page_until_grouped_or_refused(self):
        hint = albumsets.suggestion_for(self.id("ORBITS: Low Tide"))
        self.assertEqual((hint["disc"], hint["count"], hint["album"]), (2, 3, None))
        self.assertIsNone(albumsets.suggestion_for(self.id("Harbour, Volume 1")))
        albumsets.refuse(hint["place"])
        self.assertIsNone(albumsets.suggestion_for(self.id("ORBITS: Low Tide")))
        albumsets.refuse(hint["place"], undo=True)
        self.group()
        self.assertEqual([s["place"] for s in albumsets.suggestions()], ["Singles/Kite - Paper"])

    def test_the_grouping_step_starts_filled_in(self):
        d = albumsets.draft([self.id("ORBITS: Low Tide")])
        self.assertEqual((d["title"], len(d["discs"]), d["more"]), ("ORBITS", 3, []))
        d = albumsets.draft([self.id("Harbour, Volume 1")])  # a series: only offered, the copy once
        self.assertEqual((d["title"], [x["name"] for x in d["discs"]], [x["name"] for x in d["more"]]), ("Harbour", ["Volume 1"], ["Volume 2"]))

    def test_albums_selected_on_the_wall(self):
        a, b = self.id("Harbour, Volume 2"), self.id("Paper Part 1")
        d = albumsets.draft([b, a, b])
        self.assertEqual([x["title"] for x in d["discs"]], ["Paper Part 1", "Harbour, Volume 2"], "in the order they were tapped")
        all_three = [self.id(f"ORBITS: {t}") for t in ("Remixes", "First Light", "Low Tide")]
        self.assertEqual([x["name"] for x in albumsets.draft(all_three)["discs"]], ["First Light", "Low Tide", "Remixes"], "a likely set: in disc order")
        made = self.group()
        d = albumsets.draft([b, made])
        self.assertEqual((d["title"], [x["title"] for x in d["discs"]][-1], len(d["discs"])), ("Orbits", "Paper Part 1", 4), "added to the set")
        other = self.group(("Paper Part 1", "Paper Part 2"), title="Paper")
        with self.assertRaises(albumsets.SetError):
            albumsets.draft([made, other])

    def test_titles_and_names(self):
        self.assertEqual(albumsets.propose_title(["CD 1 - Parallel", "CD 2 - Crossed"], "Kite – Parallel", "Kite"), "Parallel")
        self.assertEqual(albumsets.propose_title(["Sundown", "Sundown - Bonus Disc"], "x", "y"), "Sundown")
        self.assertEqual(albumsets.propose_title(["Mix", "Interview"], "C/1997.00 - Night Mix (Label, X97)", "y"), "Night Mix")
        self.assertEqual(albumsets.propose_name("CD 1 - Parallel", "Parallel"), "Parallel")
        self.assertEqual(albumsets.propose_name("Sundown - Bonus Disc", "Sundown"), "Bonus Disc")
        self.assertEqual(albumsets.propose_name("Sundowners", "Sundown"), "Sundowners")


class ApiTest(SetsCase):
    def setUp(self):
        super().setUp()
        self.httpd = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        self.base = f"http://127.0.0.1:{self.httpd.server_address[1]}"
        threading.Thread(target=self.httpd.serve_forever, daemon=True).start()
        self.patch = mock.patch("server.metadata.request_pass")
        self.patch.start()

    def tearDown(self):
        self.patch.stop()
        self.httpd.shutdown()
        self.httpd.server_close()
        super().tearDown()

    def call(self, path, body=None):
        data = None if body is None else json.dumps(body).encode()
        req = urllib.request.Request(self.base + path, data=data, headers={"Content-Type": "application/json"})
        try:
            with urllib.request.urlopen(req) as r:
                return r.status, json.loads(r.read())
        except urllib.error.HTTPError as e:
            with e:
                return e.code, json.loads(e.read() or b"{}")

    def test_round_trip(self):
        _, found = self.call("/api/sets/suggestions")
        self.assertEqual(len(found), 2)
        first = self.id("ORBITS: First Light")
        self.assertEqual(self.call(f"/api/albums/{first}")[1]["set_hint"]["count"], 3)
        _, d = self.call(f"/api/sets/draft?albums={first}")
        status, made = self.call("/api/sets", d)
        self.assertEqual(status, 200)
        album = self.call(f"/api/albums/{made['album']}")[1]
        self.assertEqual((album["title"], album["set_hint"]), ("ORBITS", None))
        sid = album["set_id"]
        self.assertEqual(self.call(f"/api/albums/{first}")[1]["id"], made["album"], "a link to a disc opens its set")
        self.assertEqual(self.call(f"/api/sets/{sid}", {**self.call(f"/api/sets/draft?albums={made['album']}")[1], "title": "Orbits"})[0], 200)
        _, apart = self.call(f"/api/sets/{sid}/ungroup", {})
        self.assertEqual(len(apart["albums"]), 3)
        self.assertEqual(self.call(f"/api/sets/{sid}/restore", {})[0], 200)
        self.assertEqual(self.albums()["Orbits"]["discs"], 3)

    def test_errors(self):
        self.assertEqual(self.call("/api/sets", {"title": "X", "discs": []})[0], 400)
        self.assertEqual(self.call("/api/sets/draft?albums=9999")[0], 404)
        self.assertEqual(self.call("/api/sets/draft?albums=")[0], 404)
        self.assertEqual(self.call("/api/sets/nothex/ungroup", {})[0], 404)
        self.assertEqual(self.call("/api/sets/refuse", {"place": BOX})[0], 200)
        self.assertEqual(len(self.call("/api/sets/suggestions")[1]), 1)


class OnlyItsAlbumsTest(unittest.TestCase):
    """A set or a correction works out its own albums again, not the library. It has to say the same."""

    TABLES = ("tracks", "albums", "set_discs")

    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        for where, what in ((renderers, "SETTINGS_FILE"), (config, "ART_DIR")):
            p = mock.patch.object(where, what, Path(tmp.name) / what)
            p.start()
            self.addCleanup(p.stop)
        config.ART_DIR.mkdir()
        self.addCleanup(database.connect, ":memory:", ":memory:")
        self.addCleanup(albumsets.forget)
        self.dir, self.n = Path(tmp.name), 0
        self.full = scanner.rebuild_albums
        self.whole = 0
        self.around = scanner._around
        for name, own in (("rebuild_albums", self.rebuild), ("_around", self.some)):
            p = mock.patch.object(scanner, name, own)
            p.start()
            self.addCleanup(p.stop)

    def new(self):
        self.n += 1
        database.connect(self.dir / f"library{self.n}.db", self.dir / f"user{self.n}.db")
        albumsets.forget()

    def rebuild(self, announce=True, only=None):
        if only is None:
            self.whole += 1
        return self.full(announce, only)

    def some(self, c, only):
        rows = self.around(c, only)
        if rows is None:  # not sure: the whole library after all
            self.whole += 1
        return rows

    def dump(self) -> dict:
        with database.lock():
            c = database.conn()
            return {t: [dict(r) for r in c.execute(f"SELECT * FROM {t} ORDER BY {'disc_key' if t == 'set_discs' else 'id'}")] for t in self.TABLES}

    def same(self, what):
        """The whole library, worked out anew, says what is there already."""
        self.assertEqual(self.whole, 0, f"{what}: the whole library was worked out")
        there = self.dump()
        self.full()
        for table, rows in self.dump().items():
            self.assertEqual([a for a in there[table] if a not in rows], [b for b in rows if b not in there[table]], f"{what}: {table}")
            self.assertEqual(len(rows), len(there[table]), what)

    def library(self, r):
        words = ["Amber", "Night", "Paper", "Glass", "Low Tide", "CD1", "Orbit (CD2)", "Volume 3", "Alive - CD2", "Alive - CD1", "Alive"]
        for i in range(r.randint(6, 16)):
            place = r.choice(["", "", "Kite/", "Box/", "Box (CD1)/", "Kite/Orbit/", "@more/Kite/"])
            title, artist, year = r.choice(words), r.choice(["Kite", "The Kite", "Mira"]), r.choice([0, 1999, 2004])
            folder = place + r.choice([f"CD{r.randint(1, 4)}", f"{title}", f"{title} {i}", f"{title} {i}/CD1", f"{title} - CD{r.randint(1, 3)}"])
            for n in range(r.randint(1, 3)):
                database.conn().execute(
                    "INSERT OR IGNORE INTO tracks (path, folder, mtime, size, title, artist, album, album_artist, track_no, disc_no, year, genre, duration,"
                    " codec, sample_rate, bits) VALUES (?, ?, ?, 1000, ?, ?, ?, ?, ?, ?, ?, ?, 200, 'flac', 44100, 16)",
                    (f"{folder}/{i}-{n}.flac", folder, i, f"Song {i} {n}", artist, r.choice([title, title, "Other"]), artist, n, r.choice([0, 0, 1, 2]), year,
                     r.choice(["", "Folk", "Jazz; Pop"])),
                )  # fmt: skip
        if r.random() < 0.4:  # a box found online: some folders are its discs
            units = sorted({scanner.track_disc(dict(t)) for t in database.query("SELECT * FROM tracks")})
            discs = {f"{unit}\x1f{disc}": i + 1 for i, (unit, disc) in enumerate(r.sample(units, min(len(units), 3)))}
            database.conn().execute(
                "INSERT INTO u.box_sets (parent, signature, status, title, artist, discs, fetched_at) VALUES ('Box', 's', 'found', 'The Box', 'Kite', ?, 1)",
                (json.dumps(discs),),
            )
        database.conn().commit()

    def scanned(self, r):
        """A scan between two steps: an album went, others got their covers."""
        with database.lock():
            c = database.conn()
            if r.random() < 0.5:
                gone = r.choice([k for (k,) in c.execute("SELECT DISTINCT home_key FROM tracks ORDER BY home_key")])
                c.execute("DELETE FROM tracks WHERE home_key = ?", (gone,))
            for table in ("albums", "set_discs"):
                c.execute(f"UPDATE {table} SET art_hash = 'h' || rowid, art_src = folder, art_src_mtime = 5 WHERE art_hash = '' AND rowid % 2")
            c.commit()
        self.full()
        scanner.set_covers()
        albumsets.forget()

    def test_it_says_the_same_as_the_whole_library(self):
        r = random.Random(7)
        done = Counter()
        for round_ in range(60):
            self.new()
            self.library(r)
            self.full()
            for step in range(6):
                if step == 3:
                    self.scanned(r)
                albums = database.query("SELECT id, key FROM albums ORDER BY id")
                alone = [a["id"] for a in albums if not albumsets.set_id_of(a["key"])]
                sets = [albumsets.set_id_of(a["key"]) for a in albums if albumsets.set_id_of(a["key"])]
                apart = [s["id"] for s in database.query("SELECT id FROM u.album_sets WHERE ungrouped > 0")]
                what = r.choice(["group", "group", "change", "ungroup", "restore", "correct"])
                self.whole = 0
                fields = {"title": r.choice(["Set", "Amber"]), "artist": "Kite", "year": r.choice(["", "2001"]), "genre": r.choice(["", "Pop", "Folk"])}
                try:
                    if what == "group" and len(alone) > 1:
                        albumsets.save(
                            {**fields, "discs": [{"id": i, "name": r.choice(["", "One"])} for i in r.sample(alone, r.randint(2, min(5, len(alone))))]}
                        )
                    elif what == "change" and sets:
                        sid = r.choice(sets)
                        rows = database.query("SELECT disc_key FROM u.album_set_discs WHERE set_id = ? ORDER BY position", (sid,))
                        discs = [{"ref": albumsets._ref(d["disc_key"]), "name": ""} for d in rows] + [{"id": i} for i in alone[:2]]
                        r.shuffle(discs)
                        albumsets.save({**fields, "discs": discs[: max(2, len(discs) - 1)]}, sid)
                    elif what == "ungroup" and sets:
                        albumsets.ungroup(r.choice(sets))
                    elif what == "restore" and apart:
                        albumsets.restore(r.choice(apart))
                    elif what == "correct":
                        a = r.choice(albums)
                        one = {"genre": r.choice(["Dub", None])} if albumsets.set_id_of(a["key"]) else {"title": r.choice(["New", None]), "year": "1977"}
                        albumedits.save(a["id"], one)
                    else:
                        continue
                except albumsets.SetError as e:
                    self.assertRegex(str(e), "in another set|in the library")
                    continue
                done[what] += 1
                if round_ % 2:
                    self.same(f"{round_}.{step} {what}")
            self.same(f"{round_} after all")  # and what several steps add up to
        self.assertGreater(min(done[w] for w in ("group", "change", "ungroup", "restore", "correct")), 3, done)

    def three(self) -> dict:
        self.new()
        for title in ("Pier", "Gull", "Mole", "Fold"):
            add_album(f"Mira/{title}", title, "Mira", 2001, ["Rope", "Crane"])
        self.full()
        self.whole = 0
        return {a["title"]: a["id"] for a in database.query("SELECT id, title FROM albums")}

    def test_two_sets_that_name_the_same_album(self):
        """Their discs became one album when they were tagged anew: the older set has it."""
        for change in ("genre", "ungroup"):
            ids = self.three()
            first = albumsets.save({"title": "One", "artist": "Mira", "discs": [{"id": ids["Pier"]}, {"id": ids["Gull"]}]})
            second = albumsets.save({"title": "Two", "artist": "Mira", "discs": [{"id": ids["Mole"]}, {"id": ids["Fold"]}]})
            sids = {i: albumsets.set_id_of(database.query("SELECT key FROM albums WHERE id = ?", (i,))[0]["key"]) for i in (first, second)}
            with database.lock():
                c = database.conn()
                gull = c.execute("SELECT disc_key FROM u.album_set_discs WHERE set_id = ? ORDER BY position DESC", (sids[first],)).fetchone()[0]
                c.execute("INSERT INTO u.album_set_discs (set_id, disc_key, position, name, title) VALUES (?, ?, 3, '', 'Gull')", (sids[second], gull))
                c.commit()
            self.full()
            self.whole = 0
            if change == "genre":
                albumedits.save(second, {"genre": "Dub"})
                self.assertEqual({a["title"]: a["track_count"] for a in database.query("SELECT * FROM albums")}, {"One": 4, "Two": 4})
            else:
                albumsets.ungroup(sids[first])
                self.assertEqual({a["title"]: a["track_count"] for a in database.query("SELECT * FROM albums")}, {"Pier": 2, "Two": 6})
            self.same(change)

    def test_a_correction_that_a_new_set_overtook(self):
        ids = self.three()
        real = scanner.rebuild_albums

        def late(**kw):  # another page groups it right before the correction works it out
            with mock.patch.object(scanner, "rebuild_albums", real):
                albumsets.save({"title": "Both", "artist": "Mira", "discs": [{"id": ids["Pier"]}, {"id": ids["Gull"]}]})
                return real(**kw)

        with mock.patch.object(scanner, "rebuild_albums", late):
            albumedits.save(ids["Pier"], {"title": "Jetty"})
        self.assertEqual({a["title"]: a["track_count"] for a in database.query("SELECT * FROM albums")}, {"Both": 4, "Mole": 2, "Fold": 2})
        self.same("overtaken")

    def test_a_backup_brought_back_and_not_scanned_yet(self):
        ids = self.three()
        albumsets.save({"title": "All", "artist": "Mira", "discs": [{"id": ids[t]} for t in ("Pier", "Gull", "Mole")]})
        with database.lock():  # the library as it was before the set
            database.conn().execute("UPDATE u.album_sets SET ungrouped = 1")
            database.conn().commit()
        self.full()
        with database.lock():
            database.conn().execute("UPDATE u.album_sets SET ungrouped = 0")
            database.conn().commit()
            database.conn().execute("PRAGMA main.user_version = 0")
        fold = database.query("SELECT id FROM albums WHERE title = 'Fold'")[0]["id"]
        albumedits.save(fold, {"year": "1980"})
        self.assertEqual(self.whole, 1)
        self.assertEqual({a["title"]: a["track_count"] for a in database.query("SELECT * FROM albums")}, {"All": 6, "Fold": 2})

    def test_genres_too_long_to_keep_can_be_shortened(self):
        ids = self.three()
        with database.lock():
            database.conn().execute("UPDATE tracks SET genre = ?", ("Slow; " * 80,))
            database.conn().commit()
        self.full()
        albumsets.forget()
        album = albumsets.save({"title": "Both", "artist": "Mira", "genre": "Slow", "discs": [{"id": ids["Pier"]}, {"id": ids["Gull"]}]})
        self.assertEqual(database.query("SELECT genre FROM albums WHERE id = ?", (album,))[0]["genre"], "Slow")

    def test_the_whole_library_when_it_is_not_sure(self):
        self.new()
        add_album("Mira/Pier", "Pier", "Mira", 2001, ["Rope"])
        add_album("Mira/Gull", "Gull", "Mira", 2002, ["Crane"])
        add_album("Kite/Fold", "Fold", "Kite", 2003, ["Cut"])
        self.full()
        ids = {a["title"]: a["id"] for a in database.query("SELECT id, title FROM albums")}
        body = {"title": "Both", "artist": "Mira", "discs": [{"id": ids["Pier"]}, {"id": ids["Gull"]}]}
        add_album("Kite/New", "New", "Kite", 2004, ["Glue"])  # a scan found it and did not group it yet
        album = albumsets.save(body)
        self.assertEqual({a["title"] for a in database.query("SELECT title FROM albums")}, {"Both", "Fold", "New"})
        with database.lock():  # read again with another title, and not grouped yet
            database.conn().execute("UPDATE tracks SET album = 'Ebb' WHERE folder = 'Mira/Gull'")
            database.conn().commit()
        albumsets.ungroup(albumsets.set_id_of(database.query("SELECT key FROM albums WHERE id = ?", (album,))[0]["key"]))
        self.assertEqual({a["title"] for a in database.query("SELECT title FROM albums")}, {"Pier", "Ebb", "Fold", "New"})
        self.whole = 0
        self.same("after that")


if __name__ == "__main__":
    unittest.main()
