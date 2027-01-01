"""An album whose folder is renamed or moved keeps what the owner gave it: found by its files, with one match only."""

import os
import shutil
import sqlite3
import tempfile
import time
import unittest
from email.message import Message
from pathlib import Path
from unittest import mock

from server import albumedits, albumsets, art, boxsets, config, covers, database, libraries, moved, player, playlists, renderers, scanner, trash

NOW = time.time()


def _probed(libs, vpath, cue_cache, cue_lock):
    """The tags of a pretend file, written in it: title, album, artist, track number; its length follows its size."""
    path = libraries.real(vpath, libs)
    title, album, artist, number = path.read_text().split("|")[:4]
    return {
        "title": title, "artist": artist, "album": album, "album_artist": artist, "track_no": int(number), "disc_no": 0, "year": 2001,
        "genre": "", "duration": path.stat().st_size / 7, "codec": "flac", "sample_rate": 44100, "bits": 16, "channels": 2, "has_art": 0,
    }  # fmt: skip


class DecisionsTest(unittest.TestCase):
    """One rule at a time, on what the library knows."""

    def setUp(self):
        self.c = sqlite3.connect(":memory:")
        self.addCleanup(self.c.close)
        self.c.row_factory = sqlite3.Row
        self.c.execute("CREATE TABLE tracks (id INTEGER PRIMARY KEY, path TEXT)")
        for patch in (mock.patch.object(moved, "_ids", {}), mock.patch.object(moved, "_newest", 10), mock.patch.object(moved, "_queued", frozenset({13}))):
            patch.start()
            self.addCleanup(patch.stop)

    def ids(self):
        return {r["path"]: r["id"] for r in self.c.execute("SELECT * FROM tracks")}

    def test_a_track_gets_its_id_back_only_when_it_is_new_and_nobody_holds_one_of_the_two(self):
        self.c.executemany(
            "INSERT INTO tracks VALUES (?, ?)",
            [(11, "new"), (12, "same"), (9, "older"), (13, "queued"), (14, "taken"), (2, "other"), (15, "stays"), (16, "kept")],
        )
        moved._ids.update({"a": 1, "b": 12, "c": 3, "d": 4, "e": 2, "stays": 5, "f": 6})
        pairs = {"a": "new", "b": "same", "c": "older", "d": "queued", "e": "taken", "stays": "kept", "f": "nowhere", "g": "kept"}
        with mock.patch.object(moved, "renumbered", False):
            moved._keep_ids(self.c, pairs)
            self.assertTrue(moved.renumbered)
        self.assertEqual(self.ids(), {"new": 1, "same": 12, "older": 9, "queued": 13, "taken": 14, "other": 2, "stays": 15, "kept": 16})

    def test_only_a_track_of_the_library_is_remembered_by_its_id(self):
        self.c.execute(f"CREATE TABLE gone_tracks ({moved._FIELDS}, gone_at)")
        self.c.execute("ALTER TABLE tracks ADD COLUMN home_key TEXT DEFAULT ''")
        for column in ("size", "duration", "title", "disc_no", "track_no"):
            self.c.execute(f"ALTER TABLE tracks ADD COLUMN {column} DEFAULT 0")
        self.c.execute("INSERT INTO tracks (id, path) VALUES (3, 'here')")
        with mock.patch.object(moved, "going", {}):
            moved.remember(self.c, ["here", "never"])
            self.assertEqual((moved._ids, moved.going), ({"here": 3}, {3: "here"}))

    def test_what_the_owner_gave_a_single_song_is_the_albums_own(self):
        for table, col, _ in moved._OWN:
            self.c.execute(f"CREATE TABLE IF NOT EXISTS {table} ({col}, kind, key, auto)" if col not in ("kind", "key", "auto") else
                           f"CREATE TABLE IF NOT EXISTS {table} (kind, key, auto)")  # fmt: skip
        self.c.execute("ATTACH ':memory:' AS u")
        for table, col, _ in moved._OWN:
            columns = ", ".join(dict.fromkeys((col, "kind", "key", "auto")))
            self.c.execute(f"CREATE TABLE u.{table} ({columns})")
        self.c.execute("CREATE TABLE u.playlist_tracks (track_path)")
        self.c.execute("CREATE TABLE u.track_edits (track_path)")
        self.assertFalse(moved._has_own(self.c, "k", ["p"]))
        for sql in ("INSERT INTO u.likes (kind, key) VALUES ('track', 'p')", "INSERT INTO u.playlist_tracks VALUES ('p')",
                    "INSERT INTO u.track_edits VALUES ('p')"):  # fmt: skip
            self.c.execute(sql)
            self.assertTrue(moved._has_own(self.c, "k", ["q", "p"]), sql)
            self.c.execute(f"DELETE FROM {sql.split()[2]}")

    @staticmethod
    def track(path, key="k", title="T", size=1):
        return {"path": path, "home_key": key, "size": size, "duration": 1.0, "title": title, "disc_no": 0, "track_no": 0}

    def test_a_name_that_is_gone_goes_to_the_one_track_of_the_same_sound(self):
        was = {p: self.track(p, size=n) for p, n in (("one", 1), ("two-a", 2), ("two-b", 2), ("three", 3), ("stays", 4))}
        now = {p: self.track(p, size=n) for p, n in (("ONE", 1), ("TWO", 2), ("THREE-a", 3), ("THREE-b", 3), ("stays", 4))}
        now["elsewhere"] = self.track("elsewhere", key="other")
        self.assertEqual(moved._only_gone(was, now, {"k"}), {"one": "ONE"})


class MovedTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        root = Path(self.tmp.name)
        self.music = root / "music"
        self.music.mkdir()
        self.addCleanup(self.clear)
        for target, name, value in (
            (config, "MUSIC_DIR", self.music),
            (config, "MUSIC_DIR_DISPLAY", str(self.music)),
            (config, "ART_DIR", root / "art"),
            (config, "METADATA_ONLINE", False),
            (renderers, "SETTINGS_FILE", root / "settings.json"),
            (scanner, "_probe_one", _probed),
            (scanner, "_albums_complete", mock.Mock()),
        ):
            p = mock.patch.object(target, name, value)
            p.start()
            self.addCleanup(p.stop)
        config.ART_DIR.mkdir()
        database.connect(root / "library.db", root / "user.db")
        self.clear()

    @staticmethod
    def clear():
        for kept in (scanner._seen, scanner._arriving, scanner._dirs, scanner._damaged, scanner._tries, scanner._lost, moved._ids):
            kept.clear()

    def album(self, folder, title="Orbits", artist="Ada", songs=("Dawn", "Glass", "Moon"), pad=0):
        (self.music / folder).mkdir(parents=True, exist_ok=True)
        for n, song in enumerate(songs, 1):
            f = self.music / folder / f"{n:02d}.flac"
            f.write_text(f"{song}|{title}|{artist}|{n}|{'x' * (n * 10 + pad)}")
            os.utime(f, (NOW - 9999, NOW - 9999))

    def scan(self):
        return scanner.scan()

    def key(self, folder):
        rows = database.query("SELECT DISTINCT home_key FROM tracks WHERE folder = ?", (folder,))
        self.assertEqual(len(rows), 1, folder)
        return rows[0]["home_key"]

    def give(self, folder):
        """What an owner adds to an album, a bit of everything."""
        key, path = self.key(folder), f"{folder}/02.flac"
        with database.lock():
            c = database.conn()
            c.execute("INSERT INTO u.likes (profile, kind, key, created) VALUES ('', 'album', ?, 1)", (key,))
            c.execute("INSERT INTO u.likes (profile, kind, key, created) VALUES ('', 'track', ?, 1)", (path,))
            c.execute("INSERT INTO u.album_tags (album_key, tag, created) VALUES (?, 'night', 1)", (key,))
            c.execute("INSERT INTO u.plays (track_path, album_key, title, artist, album, duration, played_at) VALUES (?, ?, '', '', '', 9, 1)", (path, key))
            c.execute("INSERT INTO u.album_covers (album_key, digest, source, url, chosen_at, auto) VALUES (?, 'mine', 'upload', '', 1, 0)", (key,))
            track = c.execute("SELECT id FROM tracks WHERE path = ?", (path,)).fetchone()[0]
            playlists.create({"name": folder, "track_ids": [track]})
            albumedits.put(c, key, "year", 1999, 2001)
            c.commit()

    def assertHas(self, folder, track="02.flac"):
        key, path = self.key(folder), f"{folder}/{track}"
        for table, col, value in (
            ("likes", "key", key), ("likes", "key", path), ("album_tags", "album_key", key), ("plays", "album_key", key),
            ("plays", "track_path", path), ("album_covers", "album_key", key), ("album_edits", "album_key", key),
            ("playlist_tracks", "track_path", path),
        ):  # fmt: skip
            rows = database.query(f"SELECT {col} FROM u.{table} /* every profile */ WHERE {col} = ?", (value,))
            self.assertEqual(len(rows), 1, f"{table} {value!r}")
        (album,) = database.query("SELECT year, art_hash FROM albums WHERE key = ?", (key,))
        self.assertEqual(album, {"year": 1999, "art_hash": "mine"}, "shown at once, not at the next scan")

    def assertLeft(self, key):
        self.assertEqual(len(database.query("SELECT 1 FROM u.album_tags WHERE album_key = ?", (key,))), 1, "kept under the old key")

    def gone(self):
        return len(database.query("SELECT 1 FROM gone_tracks"))

    def test_a_renamed_folder(self):
        self.album("Ada - Orbits")
        self.album("Other", "Other", "Kite", pad=100)
        self.scan()
        self.give("Ada - Orbits")
        (self.music / "Ada - Orbits").rename(self.music / "2001 Orbits")
        self.scan()
        self.assertHas("2001 Orbits")
        self.assertEqual(self.gone(), 0)
        (told,) = moved.listing()["albums"]
        self.assertEqual((told["title"], told["from_folder"], told["to_folder"]), ("Orbits", "Ada - Orbits", "2001 Orbits"))
        self.assertEqual(told["album_id"], database.query("SELECT id FROM albums WHERE key = ?", (self.key("2001 Orbits"),))[0]["id"])

    def _box(self, top="Ada"):
        """Two singles in a folder that are one box set, as the lookup online found."""
        self.album(f"{top}/Singles/Dawn", "Dawn", songs=("Dawn", "Dawn (long)"))
        self.album(f"{top}/Singles/Glass", "Glass", songs=("Glass", "Glass (long)", "Kite"), pad=50)
        self.scan()
        cand = boxsets.candidates()[f"{top}/Singles"]
        discs = {f"{folder}\x1f{disc}": 2 - n for n, (folder, disc, _) in enumerate(cand["discs"])}
        boxsets._store(f"{top}/Singles", cand["signature"], "found", {"mbid": "m", "title": "The Singles", "artist": "Ada", "discs": discs})
        scanner.rebuild_albums()

    def _shown(self):
        return database.query("SELECT title, folder FROM albums ORDER BY title")

    def test_a_box_set_found_online_goes_with_its_folder(self):
        """It fell apart into its discs until it was looked up again, and what it had stayed behind."""
        self._box()
        self.assertEqual(self._shown(), [{"title": "The Singles", "folder": "Ada/Singles/Glass"}], "where its first disc is")
        with database.lock():
            database.conn().execute("INSERT INTO u.album_tags (album_key, tag, created) SELECT key, 'night', 1 FROM albums")
            database.conn().commit()
        for old, new, quiet in (("Ada/Singles", "Ada/All singles", False), ("Ada", "A/Ada", True)):
            (self.music / "A").mkdir(exist_ok=True)
            (self.music / old).rename(self.music / new)
            if quiet:
                scanner.scan(folders={f"{top}/All singles{sub}" for top in ("Ada", "A/Ada") for sub in ("", "/Dawn", "/Glass")} | {"Ada", "A", "A/Ada"})
            else:
                self.scan()
            place = {False: "Ada/All singles", True: "A/Ada/All singles"}[quiet]
            self.assertEqual(self._shown(), [{"title": "The Singles", "folder": f"{place}/Glass"}])
            self.assertEqual(len(database.query("SELECT 1 FROM albums JOIN u.album_tags ON album_key = key")), 1, "with what it had")
            with mock.patch.object(config, "METADATA_ONLINE", True), mock.patch.object(boxsets, "lookup") as lookup:
                self.assertFalse(boxsets.run_pass())
            lookup.assert_not_called()

    def test_one_disc_of_a_box_set_renamed(self):
        self._box()
        (self.music / "Ada/Singles/Dawn").rename(self.music / "Ada/Singles/2 Dawn")
        self.scan()
        self.assertEqual([a["title"] for a in self._shown()], ["The Singles"])
        self.assertEqual(boxsets.to_look_up(boxsets.candidates()), [])

    def test_a_disc_outside_the_box_is_none_of_it(self):
        """A copy of it that is an album of its own, or one that the owner took out."""
        for take_out in (False, True):
            with self.subTest(take_out=take_out):
                self.doCleanups()
                self.setUp()
                self._box()
                disc, there = self.music / "Ada/Singles/Dawn", self.music / "Mix/Dawn"
                there.parent.mkdir()
                if take_out:
                    disc.rename(there)
                else:
                    shutil.copytree(disc, there)
                    self.scan()
                    with database.lock():
                        database.conn().execute("INSERT INTO u.album_tags (album_key, tag, created) VALUES (?, 'night', 1)", (self.key("Mix/Dawn"),))
                        database.conn().commit()
                    shutil.rmtree(disc)
                self.scan()
                self.assertIn({"title": "Dawn", "folder": "Mix/Dawn"}, self._shown())
                self.assertNotIn("Mix", str(database.query("SELECT * FROM u.box_sets")))
                if not take_out:
                    self.assertEqual([r["album_key"] for r in database.query("SELECT album_key FROM u.album_tags")], [self.key("Mix/Dawn")])

    def test_a_box_set_whose_files_were_all_replaced_some_time_before(self):
        self._box()
        for n, f in enumerate(sorted((self.music / "Ada/Singles").glob("*/*.flac"))):
            title, rest = f.read_text().split("|", 1)
            f.unlink()
            (f.parent / f"{f.stem} {title}.flac").write_text(f"{title}|{rest}{'y' * (n + 200)}")  # better copies, other names
        self.scan()
        with database.lock():
            database.conn().execute("UPDATE gone_tracks SET gone_at = gone_at - ?", (30 * 86400,))
            database.conn().commit()
        (self.music / "Ada/Singles").rename(self.music / "Ada/All singles")
        self.scan()
        self.assertEqual([a["title"] for a in self._shown()], ["The Singles"])

    def test_a_folder_that_is_no_set_stays_none(self):
        self.album("Other", "Other", "Kite", pad=100)
        self.album("Ada/Orbits 1", "Orbits 1")
        self.album("Ada/Orbits 2", "Orbits 2", pad=50)
        self.scan()
        albumsets.refuse("Ada")
        (self.music / "Ada/Orbits 2/03.flac").unlink()  # some time before
        self.scan()
        (self.music / "Ada").rename(self.music / "Ada Reyes")
        self.scan()
        self.assertEqual(albumsets._refused(), {"Ada Reyes"})
        shutil.rmtree(self.music / "Ada Reyes")
        self.scan()
        self.assertEqual(albumsets._refused(), {"Ada Reyes"}, "nowhere to go")

    def ids(self, folder):
        return {r["title"]: r["id"] for r in database.query("SELECT id, title FROM tracks WHERE folder = ? ORDER BY path", (folder,))}

    def queue(self, folder):
        file = self.music.parent / "queue.json"
        p = player.Player(file, poll=False)
        p.queue, p.index = player._entries(list(self.ids(folder).values())), 1
        p.version += 1
        p._save_queue()
        return p, file

    def test_the_queue_and_open_pages_know_the_tracks_of_a_renamed_folder(self):
        """Its tracks came back as others: the queue was empty, and the song that played stopped at the next request of the device."""
        self.album("Ada - Orbits")
        self.scan()
        before = self.ids("Ada - Orbits")
        p, file = self.queue("Ada - Orbits")
        (self.music / "Ada - Orbits").rename(self.music / "2001 Orbits")
        scanner.scan(folders={"Ada - Orbits", "2001 Orbits"})  # the folder check
        self.assertEqual(self.ids("2001 Orbits"), before)
        self.assertTrue(all(database.get_track(e.track) for e in p.queue))
        self.assertEqual([t["id"] for t in database.search_tracks("glass")], [before["Glass"]], "the search knows them too")
        again = player.Player(file, poll=False)  # saved before the folder was renamed
        self.assertEqual((len(again.queue), again.index), (3, 1))
        (self.music / "2001 Orbits/02.flac").rename(self.music / "2001 Orbits/02 Glass.flac")
        self.scan()
        self.assertEqual(self.ids("2001 Orbits"), before, "a file renamed inside its album")
        self.assertEqual([t["id"] for t in database.search_tracks("glass")], [before["Glass"]])
        self.assertEqual(len(player.Player(file, poll=False).queue), 3)

    def test_an_id_never_goes_to_another_song(self):
        """A name was used again since: the id of the song that had it first is nobody's."""
        self.album("Ada - Orbits")
        self.scan()
        folder, was = self.music / "Ada - Orbits", self.ids("Ada - Orbits")["Glass"]
        (folder / "02.flac").unlink()
        self.scan()
        (folder / "02.flac").write_text(f"Kite|Orbits|Ada|2|{'k' * 70}")
        self.scan()
        kite = self.ids("Ada - Orbits")["Kite"]
        (folder / "02.flac").rename(folder / "04.flac")
        (folder / "02.flac").write_text(f"Lamp|Orbits|Ada|2|{'l' * 90}")
        self.scan()
        self.assertNotIn(was, self.ids("Ada - Orbits").values())
        self.assertIn(kite, self.ids("Ada - Orbits").values())

    def test_a_saved_queue_whose_names_were_used_again(self):
        """After a restart each name leads to the song that had it when the queue was saved."""
        self.album("Ada - Orbits")
        self.scan()
        folder = self.music / "Ada - Orbits"
        _, file = self.queue("Ada - Orbits")
        os.utime(file, (time.time() - 60, time.time() - 60))
        (folder / "02.flac").rename(folder / "05.flac")
        self.scan()

        def songs():
            return [database.get_track(e.track)["title"] for e in player.Player(file, poll=False).queue]

        (folder / "02.flac").write_text(f"Kite|Orbits|Ada|2|{'k' * 70}")
        self.scan()
        self.assertEqual(songs(), ["Dawn", "Glass", "Moon"], "another song has its name")
        (folder / "02.flac").rename(folder / "06.flac")
        self.scan()
        self.assertEqual(songs(), ["Dawn", "Glass", "Moon"], "and is renamed too")
        (folder / "05.flac").unlink()
        self.scan()
        self.assertEqual(songs(), ["Dawn", "Moon"], "gone: nothing takes its place")

    def test_a_queue_and_a_page_in_the_middle_of_a_scan(self):
        """The old names have left, the new ones are not known as the same yet."""
        self.album("Ada - Orbits")
        self.scan()
        before = self.ids("Ada - Orbits")
        p, file = self.queue("Ada - Orbits")
        (self.music / "Ada - Orbits").rename(self.music / "2001 Orbits")
        real, told = moved.follow, scanner.grouping_count()

        def follow(waiting, *queued):
            p.version += 1  # the next song began
            p._save_queue()
            self.assertEqual(scanner.grouping_count(), told, "no page reads the list yet: the tracks have other ids for a moment")
            return real(waiting, *queued)

        with mock.patch.object(moved, "follow", follow):
            self.scan()
        self.assertEqual(self.ids("2001 Orbits"), before)
        self.assertGreater(scanner.grouping_count(), told)
        self.assertEqual([e.track for e in player.Player(file, poll=False).queue], list(before.values()))

    def test_a_copy_that_was_there_already_keeps_its_ids(self):
        """Somebody may have it in a queue."""
        self.album("Ada - Orbits")
        self.scan()
        shutil.copytree(self.music / "Ada - Orbits", self.music / "Copy")
        self.scan()
        copy = self.ids("Copy")
        shutil.rmtree(self.music / "Ada - Orbits")
        self.scan()
        self.assertEqual(self.ids("Copy"), copy)

    def test_an_album_that_uses_its_own_files_for_the_cover_goes_on_doing_so(self):
        self.album("Ada - Orbits")
        self.scan()
        covers.reset(database.query("SELECT id FROM albums")[0]["id"])
        self.assertEqual(covers.albums_without_cover(retry=True), [])
        (self.music / "Ada - Orbits").rename(self.music / "2001 Orbits")
        self.scan()
        self.assertEqual(covers.albums_without_cover(retry=True), [], "no other cover is looked for")

    def test_a_track_in_a_playlist_is_the_owners_too(self):
        self.album("Ada - Orbits")
        self.scan()
        (track,) = database.query("SELECT id FROM tracks WHERE path = 'Ada - Orbits/02.flac'")
        kept = playlists.create({"name": "Night", "track_ids": [track["id"]]})["id"]
        (self.music / "Ada - Orbits").rename(self.music / "2001 Orbits")
        self.scan()
        self.assertEqual(playlists.get(kept)["items"][0]["title"], "Glass")
        self.assertIsNotNone(playlists.get(kept)["items"][0]["id"])
        self.assertEqual(len(moved.listing()["albums"]), 1, "told in Settings")
        database.conn().execute("UPDATE u.playlist_tracks SET track_path = 'Ada - Orbits/02.flac'")  # as an older version would have left it
        self.scan()
        self.assertIsNotNone(playlists.get(kept)["items"][0]["id"])

    def test_the_folder_above_is_renamed(self):
        self.album("Ada/Orbits")
        self.album("Ada/Tides", "Tides", pad=50)
        self.scan()
        self.give("Ada/Orbits")
        self.give("Ada/Tides")
        (self.music / "Ada").rename(self.music / "Reyes")
        self.scan()
        self.assertHas("Reyes/Orbits")
        self.assertHas("Reyes/Tides")

    def test_the_folder_check_between_scans_follows_too(self):
        self.album("Orbits")
        self.scan()
        self.give("Orbits")
        (self.music / "Orbits").rename(self.music / "Moved")
        scanner.scan(folders={"Orbits", "Moved"})
        self.assertHas("Moved")

    def test_copied_first_and_deleted_later(self):
        self.album("Orbits")
        self.scan()
        self.give("Orbits")
        shutil.copytree(self.music / "Orbits", self.music / "Copy")
        self.scan()
        with database.lock():  # what wax-player found by itself for the copy meanwhile gives way
            c = database.conn()
            c.execute("INSERT INTO u.album_covers (album_key, digest, source, url, chosen_at, auto) VALUES (?, 'found', 'x', '', 1, 1)", (self.key("Copy"),))
            c.commit()
        self.assertEqual(moved.listing()["albums"], [], "a copy is not a move")
        shutil.rmtree(self.music / "Orbits")
        scanner.scan(folders={"Orbits"})  # only the old folder is looked at
        self.assertHas("Copy")

    def test_gone_first_and_back_days_later_elsewhere_file_by_file(self):
        self.album("Orbits")
        self.album("Other", "Other", "Kite", pad=100)
        self.scan()
        self.give("Orbits")
        shutil.move(self.music / "Orbits", self.tmp.name)
        self.scan()
        self.assertEqual(self.gone(), 3)
        away = Path(self.tmp.name) / "Orbits"
        (self.music / "Back").mkdir()
        old = database.query("SELECT DISTINCT home_key FROM gone_tracks")[0]["home_key"]
        for n in (1, 2):
            shutil.move(away / f"{n:02d}.flac", self.music / "Back")
        self.scan()
        self.assertLeft(old)  # two tracks of three: not yet
        shutil.move(away / "03.flac", self.music / "Back")
        self.scan()
        self.assertHas("Back")

    def test_what_was_measured_and_found_goes_too_and_nothing_is_told(self):
        self.album("Orbits")
        self.scan()
        with database.lock():
            c = database.conn()
            c.execute("INSERT INTO u.album_info (album_key, status, data, fetched_at) VALUES (?, 'found', '{}', 1)", (self.key("Orbits"),))
            c.execute("INSERT INTO u.album_labels VALUES (?, 'm', '[{}]', '', 1)", (self.key("Orbits"),))
            c.execute("INSERT INTO u.album_labels VALUES (?, 'm', '[]', '', 1)", (self.key("Orbits").replace("Orbits", "Moved", 1),))
            c.commit()
        (self.music / "Orbits").rename(self.music / "Moved")
        self.scan()
        for table in ("album_info", "album_labels"):
            self.assertEqual([r["album_key"] for r in database.query(f"SELECT album_key FROM u.{table}")], [self.key("Moved")])
        self.assertEqual(database.query("SELECT labels FROM u.album_labels")[0]["labels"], "[{}]", "what was found, not that nothing was")
        self.assertEqual(moved.listing()["albums"], [], "nothing of the owner's to tell about")

    def test_forgotten_after_a_while(self):
        self.album("Orbits")
        self.album("Other", "Other", "Kite", pad=100)
        self.scan()
        self.give("Orbits")
        old = self.key("Orbits")
        shutil.move(self.music / "Orbits", self.tmp.name)
        self.scan()
        with database.lock():
            database.conn().execute("UPDATE gone_tracks SET gone_at = gone_at - ?", ((moved.KEEP_DAYS + 1) * 86400,))
        shutil.move(Path(self.tmp.name) / "Orbits", self.music / "Late")
        self.scan()
        self.assertLeft(old)
        self.assertEqual(self.gone(), 0)

    def test_two_that_fit_nothing_moves(self):
        self.album("Orbits")
        self.album("Copy")
        self.scan()
        self.give("Orbits")
        old = self.key("Orbits")
        shutil.copytree(self.music / "Copy", self.music / "Copy 2")
        shutil.rmtree(self.music / "Orbits")
        self.scan()
        self.assertLeft(old)
        shutil.rmtree(self.music / "Copy 2")  # one is left: no doubt any more. It went too, and is as good a match as the first
        self.scan()
        self.assertLeft(old)

    def test_other_files_are_another_album(self):
        self.album("Orbits")
        self.album("Other", "Other", "Kite", pad=100)
        self.scan()
        self.give("Orbits")
        old = self.key("Orbits")
        shutil.rmtree(self.music / "Orbits")
        self.album("Orbits (remaster)", pad=3)  # the same names, other sizes
        self.scan()
        self.assertLeft(old)

    def test_a_single_needs_the_same_title(self):
        self.album("One", "One", songs=("Dawn",))
        self.album("Other", "Other", "Kite", pad=100)
        self.scan()
        self.give_tag("One")
        old = self.key("One")
        shutil.rmtree(self.music / "One")
        self.album("Two", "One", songs=("Dusk",))  # as long, to the byte
        self.scan()
        self.assertLeft(old)
        shutil.rmtree(self.music / "Two")
        self.scan()

    def give_tag(self, folder):
        with database.lock():
            c = database.conn()
            c.execute("INSERT INTO u.album_tags (album_key, tag, created) VALUES (?, 'night', 1)", (self.key(folder),))
            c.commit()

    def test_files_renamed_inside_their_album(self):
        self.album("Orbits")
        self.scan()
        self.give("Orbits")
        for f in sorted((self.music / "Orbits").iterdir()):
            f.rename(f.with_name(f"Track {f.name}"))
        self.scan()
        self.assertHas("Orbits", "Track 02.flac")
        self.assertEqual(moved.listing()["albums"], [], "the folder is where it was")
        self.assertEqual(self.gone(), 0)

    def lines(self, playlist):
        return [(i["title"] if i["id"] is not None else None) for i in playlists.get(playlist)["items"]]

    def numbered(self, *names):
        """The files of Ada's album in this order from now on: 01, 02... A name with a "+" is a new song."""
        folder = self.music / "Ada - Orbits"
        songs = {f.read_text().split("|")[0]: f.read_text() for f in folder.glob("*.flac")}
        times = {f.read_text().split("|")[0]: f.stat().st_mtime for f in folder.glob("*.flac")}
        for f in folder.glob("*.flac"):
            f.unlink()
        for n, name in enumerate(names, 1):
            text = songs.get(name) or f"{name}|Orbits|Ada|{n}|{'y' * (200 + n)}"
            f = folder / f"{n:02d}.flac"
            f.write_text(text)
            os.utime(f, (times.get(name, NOW - 500),) * 2)

    def everything(self):
        """A like and a playlist of all four, and the plays of each."""
        self.album("Ada - Orbits", songs=("Dawn", "Glass", "Moon", "Rust"))
        self.scan()
        rows = database.query("SELECT id, path, title, home_key FROM tracks ORDER BY path")
        with database.lock():
            c = database.conn()
            for r in rows[1:3]:  # Glass and Moon
                c.execute("INSERT INTO u.likes (profile, kind, key, created) VALUES ('', 'track', ?, 1)", (r["path"],))
            for r in rows:
                c.execute(
                    "INSERT INTO u.plays (track_path, album_key, title, artist, album, duration, played_at) VALUES (?, ?, ?, '', '', 9, 1)",
                    (r["path"], r["home_key"], r["title"]),
                )
            c.commit()
        return playlists.create({"name": "All", "track_ids": [r["id"] for r in rows]})["id"]

    def assertWithTheMusic(self, liked=("Glass", "Moon")):
        got = database.query("SELECT t.title FROM u.likes l /* every profile */ JOIN tracks t ON t.path = l.key ORDER BY t.title")
        self.assertEqual(tuple(r["title"] for r in got), liked)
        for r in database.query("SELECT t.title, p.title AS was FROM u.plays p /* every profile */ JOIN tracks t ON t.path = p.track_path"):
            self.assertEqual(r["title"], r["was"])

    def test_files_numbered_anew(self):
        for names, lines, liked in (
            (("+New", "Dawn", "Glass", "Moon", "Rust"), ["Dawn", "Glass", "Moon", "Rust"], ("Glass", "Moon")),
            (("Dawn", "Moon", "Glass", "Rust"), ["Dawn", "Glass", "Moon", "Rust"], ("Glass", "Moon")),
            (("Rust", "Dawn", "Glass", "Moon"), ["Dawn", "Glass", "Moon", "Rust"], ("Glass", "Moon")),
            (("Glass", "Moon", "Rust"), [None, "Glass", "Moon", "Rust"], ("Glass", "Moon")),
            (("Dawn", "Moon", "Rust"), ["Dawn", None, "Moon", "Rust"], ("Moon",)),
        ):
            with self.subTest(names):
                shutil.rmtree(self.music / "Ada - Orbits", ignore_errors=True)
                for table in ("likes", "plays", "playlists", "playlist_tracks", "old_names", "last_changes"):
                    database.conn().execute(f"DELETE FROM u.{table} /* every profile */")
                database.conn().execute("DELETE FROM tracks")
                database.conn().execute("DELETE FROM gone_tracks")
                p = self.everything()
                self.numbered(*names)
                self.scan()
                self.assertEqual(self.lines(p), lines)
                self.assertWithTheMusic(liked)
                self.scan()
                self.assertEqual(self.lines(p), lines, "and it stays so")

    def test_the_numbers_of_a_set_made_one_disc_follow(self):
        self.album("Ada - Orbits", songs=("Dawn", "Glass", "Moon", "Rust"))
        self.album("Kite - Tide", "Tide", "Kite", songs=("Ebb", "Salt"), pad=300)
        self.scan()
        d = albumsets.draft([r["id"] for r in database.query("SELECT id FROM albums ORDER BY title")])
        order = ["Salt", "Rust", "Dawn", "Ebb", "Moon", "Glass"]
        ids = {t["title"]: t["id"] for t in d["tracks"]}
        album = albumsets.save({"title": "Both", "discs": d["discs"], "merged": True, "tracks": [{"id": ids[name]} for name in order]})

        def shown():
            return [t["title"] for t in database.get_album(album)["tracks"]]

        self.assertEqual(shown(), order)
        self.numbered("Moon", "Rust", "Dawn", "Glass")
        self.scan()
        self.assertEqual(shown(), order, "files numbered anew")
        (self.music / "Ada - Orbits").rename(self.music / "2001 Orbits")
        self.scan()
        self.assertEqual(shown(), order, "the folder renamed")
        self.assertEqual([t["track_no"] for t in database.get_album(album)["tracks"]], [1, 2, 3, 4, 5, 6])

    def test_a_song_whose_name_another_took_is_known_again_when_it_is_back(self):
        p = self.everything()
        dawn = (self.music / "Ada - Orbits/01.flac").read_text()
        self.numbered("Glass", "Moon", "Rust")
        self.scan()
        self.assertEqual(self.lines(p), [None, "Glass", "Moon", "Rust"])
        back = self.music / "Ada - Orbits/09.flac"
        back.write_text(dawn)
        os.utime(back, (NOW - 9999,) * 2)
        self.scan()
        self.assertEqual(self.lines(p), ["Dawn", "Glass", "Moon", "Rust"])
        self.assertWithTheMusic()

    def test_another_copy_of_a_song_or_new_tags_in_its_place_move_nothing(self):
        p = self.everything()
        f = self.music / "Ada - Orbits/02.flac"
        f.write_text(f.read_text() + "x" * 70)  # a better copy: another size, another length
        self.scan()
        self.assertEqual(self.lines(p), ["Dawn", "Glass", "Moon", "Rust"])
        self.assertWithTheMusic()
        f.write_text(f.read_text().replace("Glass|", "Glazz|"))  # the same size: only the title
        os.utime(f, (NOW, NOW))
        self.scan()
        self.assertEqual(self.lines(p), ["Dawn", "Glazz", "Moon", "Rust"])
        self.assertEqual(database.query("SELECT 1 FROM u.old_names"), [])

    def test_numbered_anew_and_the_tags_written_too(self):
        p = self.everything()

        def longer(libs, vpath, *more):  # the size changes with the tags, the length does not
            t = _probed(libs, vpath, *more)
            return {**t, "duration": {"Dawn": 100.5, "Glass": 200.25, "Moon": 300.0, "Rust": 90.0}.get(t["title"], 50)}

        with mock.patch.object(scanner, "_probe_one", longer):
            for f in (self.music / "Ada - Orbits").glob("*.flac"):
                os.utime(f, (NOW - 5000,) * 2)
            self.scan()
            self.numbered("+New", "Dawn", "Glass", "Moon", "Rust")
            for n, f in enumerate(sorted((self.music / "Ada - Orbits").glob("*.flac"))):
                f.write_text(f.read_text() + "tag" * (n + 1))
            self.scan()
        self.assertEqual(self.lines(p), ["Dawn", "Glass", "Moon", "Rust"])
        self.assertWithTheMusic()

    def test_a_song_deleted_after_the_others_were_numbered_anew(self):
        p = self.everything()
        self.numbered("+New", "Dawn", "Glass", "Moon", "Rust")
        self.scan()
        moon = self.music / "Ada - Orbits/04.flac"
        text, when = moon.read_text(), moon.stat().st_mtime
        moon.unlink()
        self.scan()
        self.assertEqual(self.lines(p), ["Dawn", "Glass", None, "Rust"], "never the song that had its name before")
        moon.write_text(text)
        os.utime(moon, (when, when))
        self.scan()
        self.assertEqual(self.lines(p), ["Dawn", "Glass", "Moon", "Rust"])
        self.assertWithTheMusic()

    def test_deleted_first_and_moved_up_by_a_later_scan(self):
        p = self.everything()
        (self.music / "Ada - Orbits/02.flac").unlink()
        self.scan()
        self.numbered("Dawn", "Moon", "Rust")
        self.scan()
        self.assertEqual(self.lines(p), ["Dawn", None, "Moon", "Rust"])
        self.assertWithTheMusic(("Moon",))

    def test_the_folder_renamed_after_a_song_went(self):
        p = self.everything()
        dawn = (self.music / "Ada - Orbits/01.flac").read_text()
        self.numbered("Glass", "Moon", "Rust")
        self.scan()
        (self.music / "Ada - Orbits").rename(self.music / "Orbits (2)")
        self.scan()
        self.assertEqual(self.lines(p), [None, "Glass", "Moon", "Rust"])
        self.assertWithTheMusic()
        (self.music / "Orbits (2)/09.flac").write_text(dawn)
        self.scan()
        self.assertEqual(self.lines(p), ["Dawn", "Glass", "Moon", "Rust"], "back, in the album under its new name")

    def test_two_albums_in_one_folder(self):
        folder = self.music / "Both"
        folder.mkdir()

        def put(*songs):
            for f in folder.glob("*"):
                f.unlink()
            for n, (song, album) in enumerate(songs, 1):
                f = folder / f"{n:02d}.flac"
                f.write_text(f"{song}|{album}|Ada|{n}|{'x' * 20 * len(song)}{song}")
                os.utime(f, (NOW - 900 * n,) * 2)

        songs = [("Dawn", "Orbits"), ("Glasses", "Orbits"), ("Kitesong", "Tides"), ("Loom", "Tides")]
        put(*songs)
        self.scan()
        p = playlists.create({"name": "All", "track_ids": [r["id"] for r in database.query("SELECT id FROM tracks ORDER BY path")]})["id"]
        put(("Overture", "Orbits"), *songs)
        self.scan()
        self.assertEqual(self.lines(p), [s for s, _ in songs])

    def liked_by_name(self):
        """A like for each file: afterwards none may have joined another."""
        with database.lock():
            for r in database.query("SELECT path FROM tracks"):
                database.conn().execute("INSERT INTO u.likes (profile, kind, key, created) VALUES ('', 'track', ?, 1)", (r["path"],))
            database.conn().commit()
        return self.likes()

    def likes(self):
        return sorted(r["key"] for r in database.query("SELECT key FROM u.likes /* every profile */"))

    def test_the_same_song_twice_in_an_album_stays_with_the_names(self):
        self.album("Ada - Orbits", songs=("Dawn", "Glass", "Moon"))
        folder = self.music / "Ada - Orbits"
        (folder / "04.flac").write_text((folder / "02.flac").read_text())
        self.scan()
        before = self.liked_by_name()
        files = [f.read_text() for f in sorted(folder.glob("*.flac"))]
        for n, text in enumerate([files[1], files[0], files[1], files[2]], 1):
            (folder / f"{n:02d}.flac").write_text(text)
            os.utime(folder / f"{n:02d}.flac", (NOW - 700 - n,) * 2)
        self.scan()
        self.assertEqual(self.likes(), before, "which of the two is which nobody can say")

    def test_a_better_copy_numbered_anew_stays_with_the_names(self):
        p = self.everything()
        folder = self.music / "Ada - Orbits"
        dawn, glass, moon, rust = (f.read_text() for f in sorted(folder.glob("*.flac")))
        for n, text in enumerate([glass + "x" * 90, dawn + "x" * 90, moon, rust], 1):  # another size, another length, only the title is the same
            (folder / f"{n:02d}.flac").write_text(text)
            os.utime(folder / f"{n:02d}.flac", (NOW - 700 - n,) * 2)
        self.scan()
        self.assertEqual(self.lines(p), ["Glass", "Dawn", "Moon", "Rust"], "as before this: a title alone does not say enough")

    def put(self, *files):
        """The album's files written anew: (title, sound, album) each."""
        folder = self.music / "Ada - Orbits"
        folder.mkdir(exist_ok=True)
        for f in folder.glob("*.flac"):
            f.unlink()
        for n, (title, sound, album) in enumerate(files, 1):
            f = folder / f"{n:02d}.flac"
            f.write_text(f"{title}|{album}|Ada|{n}|{sound}")
            os.utime(f, (NOW - 500 - n * len(title + album + sound),) * 2)

    def test_titles_put_right_where_they_are(self):
        self.put(("Dawn", "a" * 100, "Orbits"), ("Glasses", "b" * 200, "Orbits"), ("Moon", "c" * 300, "Orbits"))
        self.scan()
        before = self.liked_by_name()
        self.put(("Dawn", "a" * 100, "Orbits"), ("Moon", "b" * 200, "Orbits"), ("Glasses", "c" * 300, "Orbits"))
        self.scan()
        self.assertEqual(self.likes(), before)
        self.assertEqual(database.query("SELECT * FROM u.old_names"), [], "no file has another name")

    def test_one_track_of_the_album_gets_another_album_too(self):
        songs = [("Dawn", "a" * 100, "Orbits"), ("Glass", "b" * 200, "Orbits"), ("Moon", "c" * 300, "Orbitz")]
        self.put(*songs)
        self.scan()
        before = self.liked_by_name()
        self.put(("New", "d" * 50, "Orbits"), *[(t, s, "Orbits") for t, s, _ in songs])
        self.scan()
        self.assertEqual(self.likes(), before, "Moon is still there: nothing is set aside, nothing joins another")

    def test_one_of_two_copies_deleted_and_the_rest_moved_up(self):
        songs = {n: (n, x * 100 * i, "Orbits") for i, (n, x) in enumerate((("Dawn", "a"), ("Glass", "b"), ("Moon", "c"), ("Rust", "d")), 1)}
        self.put(songs["Dawn"], songs["Glass"], songs["Glass"], songs["Moon"], songs["Rust"])
        self.scan()
        p = playlists.create({"name": "All", "track_ids": [r["id"] for r in database.query("SELECT id FROM tracks ORDER BY path")]})["id"]
        self.put(*songs.values())
        self.scan()
        lines = self.lines(p)
        self.assertEqual([lines[i] for i in (0, 1, 3, 4)], ["Dawn", "Glass", "Moon", "Rust"])
        self.album("Bo - Tides")
        self.scan()
        self.assertEqual(self.lines(p), ["Dawn", "Glass", "Glass", "Moon", "Rust"], "the deleted copy's is with the other one")

    def test_a_scan_stopped_before_the_albums_were_grouped(self):
        p = self.everything()
        self.numbered("+New", "Dawn", "Glass", "Moon", "Rust")
        with mock.patch.object(scanner, "rebuild_albums", side_effect=RuntimeError("stopped")), self.assertRaises(RuntimeError):
            self.scan()
        self.scan()
        self.assertEqual(self.lines(p), ["Dawn", "Glass", "Moon", "Rust"])
        self.assertWithTheMusic()

    def test_what_was_noted_long_ago_moves_nothing(self):
        self.everything()
        before = self.likes()
        self.numbered("+New", "Dawn", "Glass", "Moon", "Rust")
        with mock.patch.object(moved, "follow", side_effect=RuntimeError("stopped")), self.assertRaises(RuntimeError):
            self.scan()
        with database.lock():
            database.conn().execute("UPDATE read_tracks SET noted_at = noted_at - ?", (moved.NOTE_DAYS * 86400 + 60,))
            database.conn().commit()
        self.scan()
        self.assertEqual(self.likes(), before)

    def test_an_error_in_the_middle_changes_nothing(self):
        for new in (("+New", "Dawn", "Glass", "Moon", "Rust"), ("Glass", "Moon", "Rust"), ("Glass", "Dawn", "Rust", "Moon")):
            with self.subTest(new=new):
                self.doCleanups()
                self.setUp()
                p = self.everything()
                before = self.likes()
                self.numbered(*new)
                real = moved.userdata.move_tracks
                called = []

                def move(c, pairs, real=real, called=called):
                    real(c, pairs)
                    called.append(dict(pairs))
                    if any(old != to for old, to in pairs.items()):
                        raise RuntimeError("in the middle")

                with mock.patch.object(moved.userdata, "move_tracks", move), self.assertRaises(RuntimeError):
                    self.scan()
                self.assertTrue(called)
                self.assertFalse(database.conn().in_transaction)
                self.assertEqual(self.likes(), before, "nothing half done")
                self.assertTrue(moved.noted())
                self.scan()
                self.assertEqual(self.lines(p), [s if s in new else None for s in ("Dawn", "Glass", "Moon", "Rust")])
                self.assertWithTheMusic()

    def test_nothing_goes_where_it_is_not_known_who_was_there(self):
        """Two copies became one: which of the two it is nobody can say. So that name keeps what it has, and no other song's is added to it."""
        self.album("Ada - Orbits", songs=("Dawn", "Glass", "Moon"))
        folder = self.music / "Ada - Orbits"
        dawn, glass, moon = (f.read_text() for f in sorted(folder.glob("*.flac")))
        (folder / "04.flac").write_text(glass)
        self.scan()
        with database.lock():
            for r in database.query("SELECT path FROM tracks ORDER BY path"):
                database.conn().execute("INSERT INTO u.likes (profile, kind, key, created) VALUES ('', 'track', ?, 1)", (r["path"],))
            database.conn().commit()
        for n, text in enumerate([glass, dawn, "New|Orbits|Ada|1|yyy", moon], 1):
            (folder / f"{n:02d}.flac").write_text(text)
            os.utime(folder / f"{n:02d}.flac", (NOW - 700 - n,) * 2)
        self.scan()
        self.assertEqual(database.query("SELECT COUNT(*) AS n FROM u.likes /* every profile */")[0]["n"], 4, "no two of them became one")
        self.assertEqual([r["key"] for r in database.query("SELECT key FROM u.likes /* every profile */ WHERE key NOT IN (SELECT path FROM tracks)")], [])

    def test_a_file_still_being_written_holds_the_folder_back(self):
        p = self.everything()
        self.numbered("+New", "Dawn", "Glass", "Moon", "Rust")
        late = self.music / "Ada - Orbits/03.flac"
        when = late.stat().st_mtime
        os.utime(late)
        scanner.scan(settle=True)
        self.assertTrue(moved.noted(), "looked at when all of it is read")
        self.assertEqual([r["title"] for r in database.query("SELECT title FROM tracks ORDER BY path")], ["Dawn", "Glass", "Moon", "Rust", "Rust"])
        self.assertEqual(self.lines(p), ["Dawn", "Glass", "Moon", "Rust"], "until then the names show what they were")
        os.utime(late, (when - 60, when - 60))
        self.scan()
        self.assertEqual(self.lines(p), ["Dawn", "Glass", "Moon", "Rust"])
        self.assertWithTheMusic()
        self.assertFalse(moved.noted())

    def test_a_song_deleted_beside_a_better_copy_or_an_equal_song(self):
        songs = {n: (n, x * 100 * i, "Orbits") for i, (n, x) in enumerate((("Dawn", "a"), ("Glass", "b"), ("Moon", "c"), ("Rust", "d")), 1)}
        self.put(*songs.values())
        self.scan()
        p = playlists.create({"name": "All", "track_ids": [r["id"] for r in database.query("SELECT id FROM tracks ORDER BY path")]})["id"]
        self.put(("Glass", "b" * 777, "Orbits"), songs["Moon"], songs["Rust"])  # nobody can say what 01 is now
        self.scan()
        self.assertEqual(self.lines(p), ["Glass", "Moon", "Rust", "Rust"], "the names stay, and the song whose name is gone is found")
        self.assertEqual(database.query("SELECT path FROM gone_tracks"), [], "nothing is set aside")

    def test_a_move_is_not_made_twice(self):
        p = self.everything()
        glass = (self.music / "Ada - Orbits/02.flac").read_text()
        real, was = moved._follow, {}
        for names, there in (
            (("Glass", "Dawn", "Moon", "Rust"), ["Dawn", "Glass", "Moon", "Rust"]),
            (("+New", "Glass", "Dawn", "Moon", "Rust"), ["Dawn", "Glass", "Moon", "Rust"]),
            (("+New", "Dawn", "Moon", "Rust"), ["Dawn", None, "Moon", "Rust"]),  # Glass is deleted: set aside
        ):

            def follow(c, waiting):
                for t in ("read_tracks", "gone_tracks"):
                    was[t] = [tuple(r) for r in c.execute(f"SELECT * FROM {t}")]  # noqa: B023
                return real(c, waiting)

            self.numbered(*names)
            with mock.patch.object(moved, "_follow", follow):
                self.scan()
            self.assertEqual(self.lines(p), there)
            with database.lock():  # the library as it was the moment before, the owner's data as it is
                c = database.conn()
                for t, rows in was.items():
                    c.execute(f"DELETE FROM {t}")
                    for r in rows:
                        c.execute(f"INSERT INTO {t} VALUES ({', '.join('?' * len(r))})", r)
                c.commit()
            self.scan()
            self.assertEqual(self.lines(p), there, names)
        (self.music / "Ada - Orbits/05.flac").write_text(glass)
        self.scan()
        self.assertEqual(self.lines(p), ["Dawn", "Glass", "Moon", "Rust"], "set aside once, and back")
        self.assertWithTheMusic()

    def test_a_move_made_while_the_clock_was_ahead_holds_nothing_back(self):
        p = self.everything()
        self.numbered("+New", "Dawn", "Glass", "Moon", "Rust")
        self.scan()
        with database.lock():
            database.conn().execute("UPDATE u.old_names SET at = at + 7200")
            database.conn().commit()
        self.numbered("Dawn", "Glass", "Moon", "Rust")
        self.scan()
        self.assertEqual(self.lines(p), ["Dawn", "Glass", "Moon", "Rust"])
        self.assertWithTheMusic()

    def test_a_folder_does_not_wait_for_ever(self):
        p = self.everything()
        file = self.music / "Ada - Orbits/02.flac"
        text, when = file.read_text(), file.stat().st_mtime
        file.write_text(text[:40])  # written over with itself, looked at in the middle
        scanner.scan(settle=True)
        file.write_text(text)
        os.utime(file, (when, when))
        scanner.scan(settle=True)
        self.assertNotIn("Ada - Orbits", scanner._unread_folders())
        self.numbered("+New", "Dawn", "Glass", "Moon", "Rust")
        scanner.scan(settle=True)
        self.assertEqual(self.lines(p), ["Dawn", "Glass", "Moon", "Rust"])
        self.assertWithTheMusic()

        grows = self.music / "Ada - Orbits/99.flac"  # a recording that never ends
        self.numbered("Dawn", "Glass", "Moon", "Rust")
        for n in range(3):
            grows.write_text("Tape|Orbits|Ada|99|" + "z" * n)
            scanner.scan(settle=True)
        self.assertEqual(self.lines(p), ["Dawn", "Glass", "Moon", None], "Rust's old name is gone, its new one waits")
        self.assertEqual(database.query("SELECT title FROM tracks ORDER BY path")[0]["title"], "+New", "it waits")
        with scanner._watch_lock:
            scanner._held["Ada - Orbits"] -= scanner.HOLD_MOST
        grows.write_text("Tape|Orbits|Ada|99|" + "z" * 9)
        scanner.scan(settle=True)
        self.assertEqual(self.lines(p), ["Dawn", "Glass", "Moon", "Rust"])
        self.assertEqual(database.query("SELECT title FROM tracks ORDER BY path")[0]["title"], "Dawn", "but not for ever")
        self.assertWithTheMusic()

    def one_cannot_be_read(self, opens=False):
        """The songs have new numbers, and Moon cannot be read in its new place while this goes on."""
        p = self.everything()
        self.numbered("+New", "Dawn", "Glass", "Moon", "Rust")

        def probe(libs, vpath, *a):
            return None if vpath == "Ada - Orbits/04.flac" else _probed(libs, vpath, *a)

        lost = mock.patch.multiple(scanner, _probe_one=probe, _opens=lambda rel, libs: opens)
        lost.start()
        self.addCleanup(mock.patch.stopall)
        self.scan()
        self.scan()  # a second look before it can be read settles nothing
        return p, lost

    def test_a_folder_waits_for_a_file_that_cannot_be_read(self):
        p, lost = self.one_cannot_be_read()
        lost.stop()
        self.scan()
        self.assertEqual(self.lines(p), ["Dawn", "Glass", "Moon", "Rust"])
        self.assertWithTheMusic()

    def test_a_folder_waits_for_the_second_try_of_a_file_that_seems_damaged(self):
        p, lost = self.one_cannot_be_read(opens=True)
        self.assertEqual(list(scanner._tries), ["Ada - Orbits/04.flac"])
        lost.stop()
        scanner._tries["Ada - Orbits/04.flac"] = 0, 0.0  # ten minutes later
        self.scan()
        self.assertEqual((self.lines(p), scanner._tries), (["Dawn", "Glass", "Moon", "Rust"], {}))
        self.assertWithTheMusic()

    def test_it_waits_too_while_its_folder_cannot_be_looked_at_and_for_a_second_try(self):
        p, lost = self.one_cannot_be_read(opens=True)
        scandir, stops = os.scandir, "Ada - Orbits"

        def breaks(path="."):
            if str(path).endswith(stops):
                raise OSError(5, "Input/output error", str(path))
            return scandir(path)

        with mock.patch.object(scanner.os, "scandir", breaks):
            self.look("Ada - Orbits")
            self.scan()
        self.assertEqual(list(scanner._tries), ["Ada - Orbits/04.flac"], "out of reach is not gone")
        scanner._tries["Ada - Orbits/04.flac"] = 0, 0.0
        self.scan()
        self.assertEqual(scanner._tries["Ada - Orbits/04.flac"][0], 1, "the first try did not help")
        lost.stop()
        scanner._tries["Ada - Orbits/04.flac"] = 1, 0.0
        self.scan()
        self.assertEqual((self.lines(p), scanner._tries), (["Dawn", "Glass", "Moon", "Rust"], {}))
        self.assertWithTheMusic()

    def look(self, *folders):
        return scanner.scan(settle=True, folders=set(folders))

    def test_looks_at_other_folders_or_at_none_do_not_settle_it(self):
        p, lost = self.one_cannot_be_read()
        self.album("Kim - Else", title="Else", artist="Kim")
        self.look("Kim - Else")
        scandir, stops = os.scandir, "Ada - Orbits"

        def breaks(path="."):
            if str(path).endswith(stops):
                raise OSError(5, "Input/output error", str(path))
            return scandir(path)

        with mock.patch.object(scanner.os, "scandir", breaks):
            self.look("Ada - Orbits")
            self.scan()
        self.assertEqual(list(scanner._lost), ["Ada - Orbits/04.flac"])
        lost.stop()
        self.scan()
        self.assertEqual((self.lines(p), scanner._lost), (["Dawn", "Glass", "Moon", "Rust"], {}))
        self.assertWithTheMusic()

    def test_nothing_waits_for_a_file_that_is_gone_or_as_it_was(self):
        for back in (True, False):
            with self.subTest(back=back):
                folder = f"Ada - {back}"
                self.album(folder, title=folder)
                self.scan()
                file = self.music / folder / "02.flac"
                text, when = file.read_text(), file.stat().st_mtime
                file.write_text(text + "more")
                with mock.patch.multiple(scanner, _probe_one=lambda *a: None, _opens=lambda rel, libs: False):
                    self.scan()
                self.assertEqual(list(scanner._lost), [f"{folder}/02.flac"])
                if back:
                    file.write_text(text)
                    os.utime(file, (when, when))
                else:
                    file.unlink()
                self.look(folder)
                self.assertEqual(scanner._lost, {})

    def test_but_not_for_ever(self):
        p, _ = self.one_cannot_be_read()
        self.assertEqual(self.lines(p)[:3], ["+New", "Dawn", "Glass"], "it waits")
        scanner._lost["Ada - Orbits/04.flac"] -= scanner.HOLD_MOST
        self.scan()
        lines = self.lines(p)
        self.assertEqual((lines[0], lines[1], lines[3]), ("Dawn", "Glass", "Rust"))

    def test_a_scan_that_was_stopped_is_made_good_by_the_next(self):
        p = self.everything()
        self.numbered("+New", "Dawn", "Glass", "Moon", "Rust")
        with mock.patch.object(moved, "follow", side_effect=RuntimeError("stopped")):
            try:
                self.scan()
            except RuntimeError:
                pass
        self.scan()
        self.assertEqual(self.lines(p), ["Dawn", "Glass", "Moon", "Rust"])
        self.assertWithTheMusic()

    def test_a_track_taken_out_long_before_the_move(self):
        self.album("Orbits", songs=("Dawn", "Glass", "Moon", "Extra"))
        self.scan()
        self.give("Orbits")
        (self.music / "Orbits" / "04.flac").unlink()
        self.scan()
        with database.lock():
            database.conn().execute("UPDATE gone_tracks SET gone_at = gone_at - 200000")
        (self.music / "Orbits").rename(self.music / "Moved")
        self.scan()
        self.assertHas("Moved")

    def test_the_folder_comes_back_where_it_was(self):
        self.album("Orbits")
        self.album("Other", "Other", "Kite", pad=100)
        self.scan()
        self.give("Orbits")
        shutil.move(self.music / "Orbits", self.tmp.name)
        self.scan()
        shutil.move(Path(self.tmp.name) / "Orbits", self.music)
        self.scan()
        self.assertHas("Orbits")
        self.assertEqual((self.gone(), moved.listing()["albums"]), (0, []))

    def test_an_album_in_a_set_keeps_its_place(self):
        self.album("Vol 1", "Tides One")
        self.album("Vol 2", "Tides Two", pad=50)
        self.scan()
        from server import albumsets

        ids = {r["folder"]: r["id"] for r in database.query("SELECT id, folder FROM albums")}
        made = albumsets.save({"title": "Tides", "artist": "Ada", "year": 2001, "discs": [{"id": ids["Vol 1"]}, {"id": ids["Vol 2"]}]})
        self.assertIsNotNone(made)
        (self.music / "Vol 2").rename(self.music / "Volume 2")
        self.scan()
        self.assertEqual([r["title"] for r in database.query("SELECT title FROM albums")], ["Tides"])
        self.assertEqual({r["folder"] for r in database.query("SELECT folder FROM set_discs")}, {"Vol 1", "Volume 2"})

    def test_a_copy_whose_discs_are_folders_side_by_side_goes_whole(self):
        for top, pad in (("Good", 7), ("Old", 0)):
            for d in (1, 2):
                self.album(f"{top}/Blue CD{d}", f"Blue CD{d}", songs=[f"S{d}{i}" for i in range(3)], pad=d * 100 + pad)
        self.scan()
        ids = {r["folder"].split("/")[0]: r["id"] for r in database.query("SELECT id, folder FROM albums")}
        self.assertEqual(len(ids), 2)
        self.assertEqual(trash.remove(ids["Old"], ids["Good"], "Blue", Message())["moved"], 6)
        self.assertEqual([p for p in (self.music / "Old").rglob("*.flac")], [])

    def test_a_music_folder_that_is_away_takes_no_cover_along(self):
        second = self.music.parent / "second"
        second.mkdir()
        self.album("A", "A")
        with mock.patch.object(self, "music", second):
            self.album("B", "B", pad=50)
        for folder in (self.music / "A", second / "B"):
            (folder / "cover.jpg").write_bytes(b"x")
        libraries.add(str(second))
        covers = lambda: {r["title"]: r["art_hash"] for r in database.query("SELECT title, art_hash FROM albums")}  # noqa: E731
        with mock.patch.object(art, "make_thumbnails", lambda *a: "d" * 16):
            self.scan()
            self.assertEqual(covers(), {"A": "d" * 16, "B": "d" * 16})
            second.rename(second.parent / "off")
            self.scan()
            self.assertEqual(covers(), {"A": "d" * 16, "B": "d" * 16})
            (self.music / "A" / "cover.jpg").unlink()
            self.scan()
            self.assertEqual(covers()["A"], "", "a picture that was taken away is gone")

    def test_a_large_folder_renamed_keeps_the_ids(self):
        for a in range(30):
            self.album(f"Top/A{a}", f"A{a}", pad=a * 40)
        self.scan()
        ids = lambda: {r["id"] for r in database.query("SELECT id FROM tracks")}  # noqa: E731
        before = ids()
        (self.music / "Top").rename(self.music / "New")
        self.addCleanup(setattr, scanner, "_doubt", {})
        self.scan()  # not believed yet
        self.assertEqual(len(ids()), 180)
        now = time.time()
        with mock.patch.object(scanner.time, "time", lambda: now + 61):
            self.scan()
        self.assertEqual(ids(), before)

    def test_what_was_queued_from_the_new_folder_meanwhile_stays_too(self):
        for a in range(30):
            self.album(f"Top/A{a}", f"A{a}", pad=a * 40)
        self.scan()
        (self.music / "Top").rename(self.music / "New")
        self.addCleanup(setattr, scanner, "_doubt", {})
        self.scan()
        queued = {r["id"] for r in database.query("SELECT id FROM tracks WHERE folder = 'New/A3'")}
        now = time.time()
        with mock.patch.object(scanner.time, "time", lambda: now + 61), mock.patch.object(player, "queued_ids", lambda: queued):
            self.scan()
        self.assertEqual({r["id"] for r in database.query("SELECT id FROM tracks WHERE folder = 'New/A3'")}, queued)

    def test_an_album_left_without_tracks_goes_with_the_next_scan(self):
        self.album("A", "A")
        self.album("B", "B", pad=50)
        self.scan()
        shutil.rmtree(self.music / "B")
        with mock.patch.object(scanner, "rebuild_albums", side_effect=KeyboardInterrupt), self.assertRaises(KeyboardInterrupt):
            self.scan()
        self.scan()
        self.assertEqual([r["title"] for r in database.query("SELECT title FROM albums")], ["A"])

    def test_what_the_owner_added_follows_also_after_a_scan_that_was_cut_off(self):
        self.album("A", "A")
        self.scan()
        old = self.key("A")
        self.give("A")
        shutil.copytree(self.music / "A", self.music / "B")
        self.scan()
        shutil.rmtree(self.music / "A")
        with mock.patch.object(scanner, "rebuild_albums", side_effect=KeyboardInterrupt), self.assertRaises(KeyboardInterrupt):
            self.scan()
        self.scan()
        likes = [r["key"] for r in database.query("SELECT key FROM u.likes /* every profile */ WHERE kind = 'album'")]
        self.assertEqual((likes, old == self.key("B")), ([self.key("B")], False))


if __name__ == "__main__":
    unittest.main()
