"""The owner's corrections of an album: shown everywhere, undone at will, and nothing about the album is lost."""

import http.client
import http.server
import json
import re
import shutil
import sqlite3
import subprocess
import threading
import unittest
import urllib.error
import urllib.request
from unittest import mock

from server import (
    albumedits,
    albumsets,
    art,
    backup,
    config,
    covers,
    database,
    duplicates,
    history,
    libstats,
    listenstats,
    metadata,
    scanner,
    spelling,
    userdata,
)
from server.handler import Handler
from tests.test_albumsets import SetsCase, add_album

FFMPEG = shutil.which("ffmpeg")
TIDE = "ORBITS: Low Tide"


class EditsCase(SetsCase):
    def setUp(self):
        super().setUp()
        self.was_online, config.METADATA_ONLINE = config.METADATA_ONLINE, False
        self.addCleanup(lambda: setattr(config, "METADATA_ONLINE", self.was_online))

    def rows(self):
        return self.user_rows()

    def key(self, album_id):
        return database.query("SELECT key FROM albums WHERE id = ?", (album_id,))[0]["key"]

    def shown(self, album_id):
        a = database.get_album(album_id)
        return (a["title"], a["artist"], a["year"], a["genre"])

    def retag(self, folder, **tags):
        """The files were tagged again: the scan reads the new tags into the same rows."""
        c = database.conn()
        c.execute(f"UPDATE tracks SET {', '.join(f'{k} = ?' for k in tags)} WHERE folder = ?", (*tags.values(), folder))
        c.commit()
        scanner.rebuild_albums()

    def listen(self, song):
        i = history.open_listen(self.track(song), 0, "r")
        history.update_listen(i, 200, 200, True, "finished")


class NothingLostTest(EditsCase):
    def setUp(self):
        super().setUp()
        self.album = self.id(TIDE)
        userdata.set_album_tags(self.album, ["sea", "late night"])
        userdata.set_like("album", self.album, True)
        userdata.set_like("track", self.track("Ebb"), True)
        userdata.record_play(self.track("Ebb"), "r")
        self.listen("Salt")
        key = self.key(self.album)
        metadata.store(key, {"status": "found", "mbid": "m1"})
        covers._store(key, "a" * 16, "upload")
        c = database.conn()
        c.execute("INSERT INTO u.album_discogs VALUES (?, 'release', 7, 1)", (key,))
        c.execute("INSERT INTO u.album_loudness VALUES (?, -14, 'tags', 3, 1)", (key,))
        c.commit()

    def test_correct_scan_correct_again_undo(self):
        data, key = self.rows(), self.key(self.album)
        tracks = database.query("SELECT id, path, album_id, home_key FROM tracks ORDER BY id")

        def same(step):
            self.assertEqual(self.rows(), data, step)
            self.assertEqual(self.key(self.album), key, step)
            self.assertEqual(database.query("SELECT id, path, album_id, home_key FROM tracks ORDER BY id"), tracks, step)
            a = database.get_album(self.album)
            self.assertEqual((a["tags"], a["liked"], a["plays"], a["listened"]), (["late night", "sea"], True, 1, 200), step)

        albumedits.save(self.album, {"title": "Low Tide", "artist": "A. Reyes", "year": "2019", "genre": "Ambient, drone"})
        same("corrected")
        self.assertEqual(self.shown(self.album), ("Low Tide", "A. Reyes", 2019, "Ambient, drone"))
        scanner.rebuild_albums()
        same("scanned")
        self.assertEqual(self.shown(self.album), ("Low Tide", "A. Reyes", 2019, "Ambient, drone"))
        albumedits.save(self.album, {"artist": "Ada R."})
        same("corrected again")
        self.assertEqual(self.shown(self.album), ("Low Tide", "Ada R.", 2019, "Ambient, drone"))
        albumedits.save(self.album, {"title": None, "artist": None, "year": None, "genre": None})
        same("undone")
        self.assertEqual(self.shown(self.album), (TIDE, "Ada Reyes", 2020, ""))
        self.assertEqual(database.query("SELECT * FROM u.album_edits"), [])

    def test_the_tags_of_the_tracks_are_kept(self):
        tags = "SELECT path, title, artist, album, album_artist, year, genre FROM tracks ORDER BY id"
        before = database.query(tags)
        albumedits.save(self.album, {"title": "Low Tide", "artist": "A. Reyes", "year": 1999, "genre": "Dub"})
        self.assertEqual(database.query(tags), before)

    def test_files_tagged_again(self):
        """Another title in the files is another key: the correction goes along, as the likes and the tags do."""
        folder = "Ada Reyes - Orbits (2020) [FLAC]/CD2"
        albumedits.save(self.album, {"title": "Low Tide", "year": 2019})
        self.retag(folder, album="ORBITS II: Low Tide", year=2021)
        a = self.albums()["Low Tide"]
        self.assertEqual((a["year"], a["liked"], a["tags"], a["plays"]), (2019, True, ["late night", "sea"], 1))
        d = albumedits.details(a["id"])["fields"]
        self.assertEqual((d["title"]["files"], d["year"]["files"]), ("ORBITS II: Low Tide", 2021), "the files' new values, beside the corrections")
        albumedits.save(a["id"], {"title": None, "year": None})
        self.assertEqual(self.shown(a["id"]), ("ORBITS II: Low Tide", "Ada Reyes", 2021, ""))

    def test_the_files_say_the_same_later(self):
        albumedits.save(self.album, {"year": 2019})
        self.assertTrue(albumedits.details(self.album)["fields"]["year"]["edited"])
        self.retag("Ada Reyes - Orbits (2020) [FLAC]/CD2", year=2019)
        self.assertFalse(albumedits.details(self.album)["fields"]["year"]["edited"], "nothing to undo")

    def test_backup_and_restore(self):
        """user.db is what a backup holds; library.db is made again from the files."""
        albumedits.save(self.album, {"title": "Low Tide", "artist": "A. Reyes"})
        for n in config.ART_SIZES:
            (config.ART_DIR / f"{'a' * 16}-{n}.jpg").write_bytes(b"x")
        copy = self.root / "restored.db"
        to = sqlite3.connect(copy)
        database.conn().backup(to, name="u")
        self.assertEqual(len(backup._chosen_cover_files(copy)), len(config.ART_SIZES), "with the owner's own picture")
        to.close()
        tracks = database.query("SELECT * FROM tracks ORDER BY id")
        database.connect(self.root / "library2.db", copy)
        c = database.conn()
        names = [k for k in tracks[0] if k not in ("id", "album_id", "album_disc", "home_key", "disc_name") and not k.startswith("edit_")]
        c.executemany(f"INSERT INTO tracks ({', '.join(names)}) VALUES ({', '.join('?' * len(names))})", [[t[n] for n in names] for t in reversed(tracks)])
        c.commit()
        scanner.rebuild_albums()
        a = self.albums()["Low Tide"]
        self.assertEqual((a["artist"], a["liked"], a["tags"], a["plays"]), ("A. Reyes", True, ["late night", "sea"], 1))
        albumedits.save(a["id"], {"title": None, "artist": None})
        self.assertEqual(self.albums()[TIDE]["artist"], "Ada Reyes")

    def test_accents_spelled_the_other_way(self):
        """A backup from a Mac opened on a NAS: the correction follows the files' spelling, like the likes."""
        import unicodedata

        add_album(unicodedata.normalize("NFC", "Zoé/Été"), "Ete", "Zoe", 2001, ["Un"])
        scanner.rebuild_albums()
        c = database.conn()
        c.execute("INSERT INTO u.album_edits VALUES (?, 'title', 'Summer', 1)", (unicodedata.normalize("NFD", "Zoé/Été") + "\x1fete",))
        c.commit()
        spelling.follow_albums()
        scanner.rebuild_albums()
        self.assertIn("Summer", self.albums())


class ShownEverywhereTest(EditsCase):
    def setUp(self):
        super().setUp()
        add_album("Mix", "The Mix", "Various Artists", 2010, ["One", "Two"])
        add_album("Guests", "With Guests", "Kite", 2011, ["Solo", "Duo"])
        c = database.conn()
        c.execute("UPDATE tracks SET artist = 'Mira' WHERE title = 'One'")
        c.execute("UPDATE tracks SET artist = 'Kite feat. Mira' WHERE title = 'Duo'")
        c.commit()
        scanner.rebuild_albums()

    def artists(self, album_id):
        return [t["artist"] for t in database.get_album(album_id)["tracks"]]

    def test_the_tracks_by_the_album_artist_follow(self):
        album = self.id("With Guests")
        albumedits.save(album, {"artist": "The Kites"})
        self.assertEqual(self.artists(album), ["The Kites", "Kite feat. Mira"], "a guest keeps the name in the files")
        t = database.get_track(self.track("Solo"))
        self.assertEqual((t["artist"], t["album"]), ("The Kites", "With Guests"), "what the player shows and sends")
        self.assertEqual(database.get_tracks([t["id"]])[t["id"]]["artist"], "The Kites")

    def test_a_compilation_keeps_its_artists(self):
        mix = self.id("The Mix")
        albumedits.save(mix, {"artist": "DJ Pier"})
        self.assertEqual(self.artists(mix)[0], "Mira")
        guests = self.id("With Guests")
        albumedits.save(guests, {"artist": "Various Artists"})
        self.assertEqual(self.artists(guests), ["Kite", "Kite feat. Mira"], "no track is by Various Artists")

    def test_one_spelling_of_an_artist(self):
        add_album("Other", "Third", "The Kite", 2012, ["Alone"])
        scanner.rebuild_albums()
        albumedits.save(self.id("Third"), {"artist": "Kite"})
        self.assertEqual({a["artist"] for a in database.list_albums() if "kite" in a["artist"].lower()}, {"Kite"})

    def test_search_and_track_list(self):
        album = self.id("With Guests")
        albumedits.save(album, {"title": "Seaside", "artist": "The Kites", "year": 1970, "genre": "Surf"})
        self.assertEqual([t["title"] for t in database.search_tracks("seaside")], ["Solo", "Duo"])
        self.assertEqual([t["title"] for t in database.search_tracks("kites solo")], ["Solo"])
        self.assertEqual(database.search_tracks("guests"), [], "the old title is gone")
        first = database.list_tracks("year")["tracks"][0]
        self.assertEqual((first["year"], first["genre"], first["album"]), (1970, "Surf", "Seaside"))
        albumedits.save(album, {"title": None})
        self.assertEqual(len(database.search_tracks("guests")), 2)

    def test_search_for_the_new_name_of_an_artist(self):
        """Their own tracks first, as for a name in the files, before a guest's track with that name for a title."""
        album = self.id("With Guests")
        c = database.conn()
        c.execute("UPDATE tracks SET title = 'Lune' WHERE title = 'Duo'")
        c.commit()
        albumedits.save(album, {"artist": "Lune"})
        self.assertEqual([t["title"] for t in database.search_tracks("lune")], ["Solo", "Lune"])

    def test_a_library_from_an_earlier_version(self):
        """Its search table read the tags: made again, with the same answers."""
        tracks = database.query("SELECT * FROM tracks ORDER BY id")
        albums = database.query("SELECT * FROM albums")
        before = re.sub(r",[^\n]*\n\s*-- what the track shows instead.*?edit_genre\s+TEXT", "", database.SCHEMA, flags=re.DOTALL)
        before = re.sub(r",\n\s*file_values[^\n]*", "", before)
        self.assertNotRegex(before, "edit_|file_values")
        old = sqlite3.connect(self.root / "old.db")
        old.executescript(before)
        old.execute("CREATE VIRTUAL TABLE tracks_fts USING fts5(title, artist, album, album_artist, content='tracks', content_rowid='id')")
        for table, rows in (("tracks", tracks), ("albums", albums)):
            names = [k for k in rows[0] if not k.startswith("edit_") and k != "file_values"]
            old.executemany(f"INSERT INTO {table} ({', '.join(names)}) VALUES ({', '.join('?' * len(names))})", [[r[n] for n in names] for r in rows])
        old.commit()
        old.close()
        database.connect(self.root / "old.db", self.root / "user.db")
        self.assertEqual(len(database.search_tracks("guests")), 2)
        self.assertEqual(self.artists(self.id("With Guests")), ["Kite", "Kite feat. Mira"], "before the first scan too")
        albumedits.save(self.id("With Guests"), {"artist": "The Kites"})
        self.assertEqual(len(database.search_tracks("kites")), 2)

    def test_stats_and_history(self):
        album = self.id("With Guests")
        self.listen("Solo")
        userdata.record_play(self.track("Solo"), "r")
        stored = self.rows()
        albumedits.save(album, {"title": "Seaside", "artist": "The Kites", "year": 1970, "genre": "Surf"})
        h = history.page()["items"][0]
        self.assertEqual((h["artist"], h["album"], h["title"]), ("The Kites", "Seaside", "Solo"))
        s = userdata.stats()
        self.assertEqual((s["top_artists"][0]["artist"], s["top_albums"][0]["album"], s["top_tracks"][0]["album"], s["recent"][0]["artist"]),
                         ("The Kites", "Seaside", "Seaside", "The Kites"))  # fmt: skip
        detail = listenstats.listening_stats()
        self.assertEqual((detail["genres"][0]["label"], detail["decades"][0]["label"]), ("Surf", "1970s"))
        self.assertIn("The Kites", [a["label"] for a in libstats.library_stats()["artists"]])
        self.assertEqual(self.rows(), stored, "the listens are not written again")
        self.listen("Solo")
        albumedits.save(album, {"title": None, "artist": None, "year": None, "genre": None})
        self.assertEqual({(h["artist"], h["album"]) for h in history.page()["items"]}, {("Kite", "With Guests")}, "undone in the history too")
        self.assertEqual(userdata.stats()["top_artists"][0]["artist"], "Kite")

    def test_history_of_a_track_gone(self):
        self.listen("Solo")
        database.conn().execute("DELETE FROM tracks WHERE title = 'Solo'")
        scanner.rebuild_albums()
        self.assertEqual(history.page()["items"][0]["artist"], "Kite")

    def test_the_same_name_twice(self):
        """Two albums with one name stay two; in two folders they are listed as possible copies."""
        a, b = self.id("With Guests"), self.id("Harbour, Volume 1")
        n = len(database.list_albums())
        albumedits.save(b, {"title": "With Guests", "artist": "Kite"})
        self.assertEqual(len(database.list_albums()), n)
        self.assertNotEqual(a, b)
        scanner.rebuild_albums()
        self.assertEqual(sorted(x["id"] for x in database.list_albums() if x["title"] == "With Guests"), sorted([a, b]))
        self.assertIn("With Guests", [g["title"] for g in duplicates.find()["groups"] if g["level"] == "warning"])


class SetTest(EditsCase):
    def test_an_album_in_a_set(self):
        """Its correction waits under its own key, and names its disc."""
        tide = self.id(TIDE)
        albumedits.save(tide, {"title": "Ebb and Flow", "artist": "A. Reyes", "genre": "Ambient"})
        self.group(("ORBITS: First Light", "Ebb and Flow", "ORBITS: Remixes"))
        album = self.albums()["Orbits"]
        self.assertIn([2, "Ebb and Flow"], album["disc_names"])
        self.assertEqual(album["artist"], "Ada Reyes")
        self.assertIn("A. Reyes", [t["artist"] for t in database.get_album(album["id"])["tracks"]])
        sid = database.get_album(album["id"])["set_id"]
        albumsets.ungroup(sid)
        self.assertEqual(self.shown(self.id("Ebb and Flow")), ("Ebb and Flow", "A. Reyes", 2020, "Ambient"))

    def test_the_genres_of_a_set(self):
        self.retag("Ada Reyes - Orbits (2020) [FLAC]/CD1", genre="Ambient")
        album = self.group()
        self.assertEqual(database.get_album(album)["genre"], "Ambient")
        sid = database.get_album(album)["set_id"]
        draft = albumsets.draft([album])
        self.assertEqual(draft["genre"], "Ambient")
        discs = [{"ref": d["ref"], "name": d["name"]} for d in draft["discs"]]
        body = {"title": "Orbits", "artist": "Ada Reyes", "year": 2020, "discs": discs}
        albumsets.save({**body, "genre": "Ambient"}, sid)
        self.assertEqual(database.query("SELECT * FROM u.album_edits"), [], "nothing changed")
        albumsets.save({**body, "genre": "Space, Ambient"}, sid)
        scanner.rebuild_albums()
        self.assertEqual(database.get_album(album)["genre"], "Space, Ambient")
        self.assertEqual(albumedits.details(album)["fields"]["genre"]["files"], "Ambient")
        with self.assertRaises(albumedits.EditError):
            albumedits.save(album, {"title": "No"})
        with self.assertRaises(albumsets.SetError):
            albumsets.save({**body, "genre": "x" * 400}, sid)
        albumsets.ungroup(sid)
        self.assertEqual(database.get_album(self.id("ORBITS: First Light"))["genre"], "Ambient")
        self.assertEqual(database.get_album(albumsets.restore(sid))["genre"], "Space, Ambient")


class MovesTest(EditsCase):
    def test_a_split_album(self):
        """The parts have titles of their own; the artist, the year and the genres go to each."""
        c = database.conn()
        key = self.key(self.id(TIDE))
        albumedits.save(self.id(TIDE), {"title": "Low Tide", "artist": "A. Reyes"})
        albumedits.follow(c, {key: {"one", "two"}}, {"one", "two"})
        rows = {(r["album_key"], r["field"]) for r in database.query("SELECT album_key, field FROM u.album_edits")}
        self.assertEqual(rows, {("one", "artist"), ("two", "artist")})

    def test_a_stray_track_takes_nothing(self):
        key = self.key(self.id(TIDE))
        albumedits.save(self.id(TIDE), {"title": "Low Tide"})
        albumedits.follow(database.conn(), {key: {"one"}}, {key, "one"})
        self.assertEqual([r["album_key"] for r in database.query("SELECT album_key FROM u.album_edits")], [key])


class InputTest(EditsCase):
    def test_cleaned(self):
        album = self.id(TIDE)
        albumedits.save(album, {"title": "  Low \n\t Tide\x00 ", "genre": "folk,, Dub ;Folk ,", "year": " 1999 "})
        self.assertEqual(self.shown(album), ("Low Tide", "Ada Reyes", 1999, "folk, Dub"))
        albumedits.save(album, {"genre": "", "year": ""})
        self.assertEqual(self.shown(album)[2:], (0, ""))

    def test_refused(self):
        album = self.id(TIDE)
        for bad in ({}, {"title": " "}, {"artist": ""}, {"title": "x" * 301}, {"title": 3}, {"title": ["a"]}, {"year": "99"}, {"year": "20x0"},
                    {"year": "0999"}, {"year": "٢٠٢٠"}, {"genre": 4}, {"title": "Good", "year": "no"}):  # fmt: skip
            with self.assertRaises(albumedits.EditError, msg=bad):
                albumedits.save(album, bad)
        with self.assertRaises(KeyError):
            albumedits.save(99999, {"title": "x"})
        self.assertEqual(self.shown(album), (TIDE, "Ada Reyes", 2020, ""))

    def test_what_the_files_say_is_no_correction(self):
        albumedits.save(self.id(TIDE), {"title": TIDE, "year": 2020})
        self.assertEqual(database.query("SELECT * FROM u.album_edits"), [])


class OnlineTest(EditsCase):
    def setUp(self):
        super().setUp()
        config.METADATA_ONLINE = True
        self.album = self.id(TIDE)
        metadata._again.clear()
        self.addCleanup(metadata._again.clear)

    def test_offered(self):
        info = {
            "status": "found",
            "mbid": "m1",
            "title": "Low Tide",
            "artist": "Ada Reyes & Co",
            "first_release_date": "2018-04",
            "genres": ["ambient", "drone", "dub", "x"],
        }
        metadata.store(self.key(self.album), info)
        d = albumedits.details(self.album)
        self.assertFalse(d["names_missing"])
        self.assertEqual(
            {f: v["online"] for f, v in d["fields"].items()}, {"title": "Low Tide", "artist": "Ada Reyes & Co", "year": 2018, "genre": "Ambient, Drone, Dub"}
        )
        metadata.store(self.key(self.album), {"status": "not_found"})
        self.assertIsNone(albumedits.details(self.album)["fields"]["title"]["online"])

    def test_names_of_an_album_found_before(self):
        metadata.store(self.key(self.album), {"status": "found", "mbid": "m1", "lead": "kept"})
        self.assertTrue(albumedits.details(self.album)["names_missing"])
        rg = {"title": "Low Tide", "artist-credit": [{"name": "Ada", "joinphrase": " & "}, {"name": "Kite"}]}
        with mock.patch.object(metadata, "http_json", return_value=rg):
            d = albumedits.details(self.album, names=True)
        self.assertEqual((d["fields"]["artist"]["online"], d["names_missing"]), ("Ada & Kite", False))
        self.assertEqual(metadata.get_info(self.key(self.album))["lead"], "kept")
        with mock.patch.object(metadata, "http_json", side_effect=AssertionError):
            albumedits.details(self.album, names=True)  # remembered

    def test_offline(self):
        metadata.store(self.key(self.album), {"status": "found", "mbid": "m1"})
        with mock.patch.object(metadata, "http_json", side_effect=OSError("down")):
            self.assertIsNone(albumedits.details(self.album, names=True)["fields"]["title"]["online"])

    def test_looked_up_again(self):
        covers._store(self.key(self.album), "", "none", auto=True)
        self.assertFalse(albumedits.save(self.album, {"year": 1999, "title": "orbits low tide"}), "the same words: the same search")
        self.assertTrue(albumedits.save(self.album, {"title": "Low Tide"}))
        self.assertIn(self.album, [a["id"] for a in covers.albums_without_cover()])
        asked = []
        with mock.patch.object(metadata, "fetch_album_info", side_effect=lambda *a: asked.append(a) or {"status": "not_found"}):
            metadata._look_again_now()
            metadata._look_again_now()
        self.assertEqual([a[:2] for a in asked], [("Low Tide", "Ada Reyes")])

    def test_a_chosen_cover_stays(self):
        covers._store(self.key(self.album), "b" * 16, "apple")
        albumedits.save(self.album, {"title": "Something Else"})
        self.assertEqual(covers.chosen(self.key(self.album))["digest"], "b" * 16)


class ApiTest(EditsCase):
    def setUp(self):
        super().setUp()
        self.httpd = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        self.port = self.httpd.server_address[1]
        threading.Thread(target=self.httpd.serve_forever, daemon=True).start()
        self.addCleanup(self.httpd.server_close)
        self.addCleanup(self.httpd.shutdown)
        self.album = self.id(TIDE)

    def call(self, path, body=None, ctype="application/json"):
        data = body if isinstance(body, bytes) or body is None else json.dumps(body).encode()
        req = urllib.request.Request(f"http://127.0.0.1:{self.port}{path}", data=data, headers={"Content-Type": ctype})
        try:
            with urllib.request.urlopen(req) as r:
                return r.status, json.loads(r.read())
        except urllib.error.HTTPError as e:
            with e:
                return e.code, json.loads(e.read())

    def test_details(self):
        status, d = self.call(f"/api/albums/{self.album}/details")
        self.assertEqual((status, d["fields"]["title"]), (200, {"value": TIDE, "files": TIDE, "online": None, "edited": False}))
        status, a = self.call(f"/api/albums/{self.album}/details", {"title": "<b>Low</b>", "year": "2019"})
        self.assertEqual((status, a["title"], a["year"], a["looking_up"]), (200, "<b>Low</b>", 2019, False))
        self.assertTrue(self.call(f"/api/albums/{self.album}/details")[1]["fields"]["title"]["edited"])
        self.assertEqual(self.call(f"/api/albums/{self.album}/details", {"title": None})[1]["title"], TIDE)
        self.assertEqual(self.call(f"/api/albums/{self.album}/details", {"title": ""}), (400, {"error": "give the album a title"}))
        self.assertEqual(self.call("/api/albums/99999/details")[0], 404)
        self.assertEqual(self.call("/api/albums/99999/details", {"title": "x"})[0], 404)
        self.assertEqual(self.call(f"/api/albums/{self.album}/details", {"title": "x"}, "text/plain")[0], 415)

    def test_upload_refused(self):
        path = f"/api/albums/{self.album}/cover/upload"
        playlist = b"#EXTM3U\n#EXTINF:1,\nfile:///etc/hosts\n"
        for body, ctype in ((b"", "image/jpeg"), (b"hello", "image/png"), (b"<svg/>", "image/svg+xml"), (playlist, "image/jpeg"), (b"GIF89a", "image/gif")):
            self.assertEqual(self.call(path, body, ctype)[0], 400, ctype)
        self.assertEqual(self.call(path, b"\xff\xd8\xff", "text/plain")[0], 415, "a form of another site cannot send it")
        self.assertEqual(self.call("/api/albums/99999/cover/upload", b"\xff\xd8\xff", "image/jpeg")[0], 404)
        conn = http.client.HTTPConnection("127.0.0.1", self.port)
        conn.putrequest("POST", path)
        conn.putheader("Content-Type", "image/jpeg")
        conn.putheader("Content-Length", str(covers.MAX_IMAGE_BYTES + 1))
        conn.endheaders()
        self.assertEqual(conn.getresponse().status, 413, "answered before it is read")
        conn.close()
        self.assertEqual(database.query("SELECT * FROM u.album_covers"), [])

    @unittest.skipIf(FFMPEG is None, "ffmpeg needed")
    def test_upload(self):
        for ext, ctype in (("jpg", "image/jpeg"), ("png", "image/png")):
            src = self.root / f"photo.{ext}"
            subprocess.run(
                [FFMPEG, "-v", "error", "-f", "lavfi", "-i", f"color={'red' if ext == 'jpg' else 'blue'}:s=64x48", "-frames:v", "1", str(src)], check=True
            )
            status, a = self.call(f"/api/albums/{self.album}/cover/upload", src.read_bytes(), ctype)
            self.assertEqual((status, a["cover_source"]), (200, "upload"), ext)
            self.assertTrue(art.art_path(f"{a['art_hash']}-300.jpg"))
        self.assertEqual([p.name for p in config.ART_DIR.iterdir() if not p.name.endswith(".jpg")], [], "the picture itself is not kept")
        scanner.refresh_art([], progress=False)
        self.assertEqual(database.get_album(self.album)["art_hash"], a["art_hash"], "a scan keeps it")
        with mock.patch.object(covers, "MAX_PIXELS", 1000):
            src = self.root / "big.png"
            subprocess.run([FFMPEG, "-v", "error", "-f", "lavfi", "-i", "color=green:s=64x48", "-frames:v", "1", str(src)], check=True)
            self.assertEqual(self.call(f"/api/albums/{self.album}/cover/upload", src.read_bytes(), "image/png")[0], 400)


class WriteFailsTest(EditsCase):
    def test_a_change_that_cannot_be_written_in_full_leaves_the_album_as_it_was(self):
        album, real, written = self.id(TIDE), albumedits.put, []

        def put(c, *a):
            if written:
                raise sqlite3.OperationalError("disk is full")
            written.append(real(c, *a))

        before = database.get_album(album)
        with mock.patch.object(albumedits, "put", put), self.assertRaises(sqlite3.OperationalError):
            albumedits.save(album, {"title": "Other", "genre": "Polka"})
        self.assertEqual(database.query("SELECT * FROM u.album_edits"), [])
        self.assertEqual(database.get_album(album)["title"], before["title"])


if __name__ == "__main__":
    unittest.main()
