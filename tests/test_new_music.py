"""New music while it is being copied: each file read once its own copy is done, the album filling in, marked arriving
until its folder is quiet; the folder check that finds new and removed folders between scans."""

import contextlib
import io
import os
import shutil
import subprocess
import tempfile
import threading
import time
import unittest
import wave
from pathlib import Path
from unittest import mock

from server import config, covers, database, duplicates, libraries, loudness, media, metadata, renderers, scanner, tags, trash

FFMPEG = shutil.which("ffmpeg")


class _Listed(list):
    """What os.scandir gave, from a list."""

    def __iter__(self):
        return self

    def __next__(self):
        if not self:
            raise StopIteration
        return self.pop(0)

    def __enter__(self):
        return self

    def __exit__(self, *_):
        self.clear()

    close = list.clear


def _tone(path: Path, title: str, album: str, track: int):
    path.parent.mkdir(parents=True, exist_ok=True)
    subprocess.run(
        [FFMPEG, "-v", "error", "-y", "-f", "lavfi", "-i", "sine=frequency=440:duration=1", "-metadata", f"title={title}",
         "-metadata", "artist=Artist", "-metadata", f"album={album}", "-metadata", f"track={track}", str(path)],
        check=True,
    )  # fmt: skip


def _image(path: Path):
    subprocess.run([FFMPEG, "-v", "error", "-y", "-f", "lavfi", "-i", "color=c=red:s=64x64", "-frames:v", "1", str(path)], check=True)


def _age(path: Path, seconds: float):
    """As a finished copy that kept the original's date."""
    t = time.time() - seconds
    os.utime(path, (t, t))


@unittest.skipIf(FFMPEG is None, "ffmpeg needed to make test files")
class NewMusicTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        root = Path(self.tmp.name)
        self.music = root / "music"
        self.music.mkdir()
        self.saved = (config.MUSIC_DIR, config.ART_DIR, config.MUSIC_DIR_DISPLAY, config.METADATA_ONLINE, renderers.SETTINGS_FILE)
        config.MUSIC_DIR, config.ART_DIR, config.MUSIC_DIR_DISPLAY, config.METADATA_ONLINE = self.music, root / "art", str(self.music), False
        renderers.SETTINGS_FILE = root / "settings.json"
        config.ART_DIR.mkdir()
        database.connect(root / "library.db", root / "user.db")
        self.clear()
        self.complete = mock.patch.object(scanner, "_albums_complete").start()
        self.addCleanup(mock.patch.stopall)
        # a whole file, to copy in parts
        self.whole = root / "whole.flac"
        _tone(self.whole, "Two", "Album", 2)

    def tearDown(self):
        self.clear()
        config.MUSIC_DIR, config.ART_DIR, config.MUSIC_DIR_DISPLAY, config.METADATA_ONLINE, renderers.SETTINGS_FILE = self.saved
        self.tmp.cleanup()

    def test_music_that_is_not_read_is_counted_by_kind(self):
        folder = self.music / "Kim" / "Two"
        folder.mkdir(parents=True)
        shutil.copy(self.whole, folder / "1.flac")
        for name in ("2.dsf", "3.DSF", "4.ogg", "cover.jpg", "rip.log", "list.m3u", "._5.dsf"):
            (folder / name).write_bytes(b"x")
        (self.music / "@eaDir").mkdir()  # the NAS's own
        (self.music / "@eaDir" / "6.dsf").write_bytes(b"x")
        changes = scanner.scan()
        self.assertEqual((changes["files"], changes["left_out"]), (1, {"DSF": 2, "OGG": 1}))
        self.assertEqual(scanner.state()["error"], "", "nothing is wrong with them")
        for f in [*folder.glob("*.[dD][sS][fF]"), folder / "4.ogg"]:
            f.unlink()
        self.assertNotIn("left_out", scanner.scan(), "nothing is said when there are none")

    def test_a_track_that_left_counts_even_when_the_scan_breaks_off(self):
        for n in (1, 2):
            shutil.copy(self.whole, self.music / f"{n}.flac")
        scanner.scan()
        (self.music / "1.flac").unlink()
        before = scanner.grouping_count()
        with mock.patch.object(scanner.moved, "follow_places", side_effect=OSError("the disk is full")), contextlib.suppress(OSError):
            scanner.scan()
        self.assertEqual(self.tracks(), ["2.flac"])
        self.assertGreater(scanner.grouping_count(), before)

    @staticmethod
    def clear():
        scanner._seen.clear()
        scanner._arriving.clear()
        scanner._dirs.clear()
        scanner._damaged.clear()
        scanner._tries.clear()
        scanner._lost.clear()

    def tracks(self):
        return sorted(r["path"] for r in database.query("SELECT path FROM tracks"))

    def look(self, check=False):
        return scanner.watch_step(libraries.roots(), check)

    def later(self, seconds):
        """Time passes for the scanner's clock: what arrived, and the files' own dates."""
        for f in scanner._arriving:
            scanner._arriving[f] -= seconds

    def test_an_album_fills_in_while_it_is_copied(self):
        album = self.music / "Artist - Album"
        one = album / "01.flac"
        _tone(one, "One", "Album", 1)
        _age(one, 3600)
        two = album / "02.flac"
        two.write_bytes(self.whole.read_bytes()[:300])  # the copy of the second track has begun
        scanner.scan(self.music, settle=True)
        self.assertEqual(self.tracks(), ["Artist - Album/01.flac"], "the finished track at once, not the one being written")
        self.assertEqual(scanner.arriving_folders(), {"Artist - Album"})
        (aid,) = scanner.arriving_album_ids()
        self.assertEqual(database.query("SELECT title FROM albums WHERE id = ?", (aid,))[0]["title"], "Album")

        two.write_bytes(self.whole.read_bytes())  # the copy goes on (written now)
        self.look()
        self.assertEqual(len(self.tracks()), 1, "still being written")
        _age(two, 600)  # the copy ends: the original's date is set on it
        self.look()
        self.assertEqual(len(self.tracks()), 1, "it changed since the last look: one more look")
        self.look()
        self.assertEqual(self.tracks(), ["Artist - Album/01.flac", "Artist - Album/02.flac"], "unchanged: read")
        self.assertEqual(scanner.arriving_folders(), {"Artist - Album"}, "the album may still grow")
        self.complete.assert_not_called()

        self.later(scanner.FOLDER_QUIET + 1)
        self.look()
        self.assertEqual(scanner.arriving_folders(), set(), "nothing arrived for a while: complete")
        self.complete.assert_called_once()

    def test_a_file_dated_in_the_future_is_read_once_it_stays_the_same(self):
        f = self.music / "Artist - Album" / "01.flac"
        f.parent.mkdir()
        f.write_bytes(self.whole.read_bytes()[:300])
        _age(f, -86400)  # a wrong clock: dated tomorrow
        scanner.scan(self.music, settle=True)
        f.write_bytes(self.whole.read_bytes())
        _age(f, -86500)
        self.look()
        self.assertEqual(self.tracks(), [], "new, then changed: still being copied")
        self.look()
        self.assertEqual(self.tracks(), ["Artist - Album/01.flac"], "unchanged since the last look")
        self.later(scanner.FOLDER_QUIET + 1)
        self.look()
        self.assertEqual(scanner.arriving_folders(), set())

    def test_a_file_moved_in_whole_is_read_at_once(self):
        f = self.music / "Artist - Moved" / "01.flac"
        _tone(f, "One", "Moved", 1)
        _age(f, 3600)
        scanner.scan(self.music, settle=True)
        self.assertEqual(self.tracks(), ["Artist - Moved/01.flac"])
        self.assertEqual(scanner.arriving_folders(), set(), "nothing was being copied")

    def test_the_folder_check_finds_new_and_removed_folders(self):
        old = self.music / "Artist - Old" / "01.flac"
        _tone(old, "Old", "Old", 1)
        _age(old, 3600)
        scanner.scan(self.music, settle=True)  # records every folder's date
        new = self.music / "Artist - New" / "01.flac"
        _tone(new, "New", "New", 1)
        _age(new, 3600)
        self.look()
        self.assertEqual(self.tracks(), ["Artist - Old/01.flac"], "without the folder check, nothing is looked at")
        self.look(check=True)
        self.assertEqual(self.tracks(), ["Artist - New/01.flac", "Artist - Old/01.flac"], "a new folder: its files")
        shutil.rmtree(self.music / "Artist - Old")
        self.look(check=True)
        self.assertEqual(self.tracks(), ["Artist - New/01.flac"], "a folder gone: its tracks leave")
        self.assertEqual(database.query("SELECT title FROM albums")[0]["title"], "New")

    def test_a_copy_over_before_the_folder_check_shows_its_cover_and_is_complete(self):
        """2026-12-18: an album copied with its files' dates kept, the copy over before the folder check found it, so never
        arriving. The page was told to reload before the cover was made and not again (a blank tile on the wall until the
        next full scan), and the slow work (album info, the cover search) waited for that scan too."""
        old = self.music / "Artist - Old" / "01.flac"
        _tone(old, "Old", "Old", 1)
        _age(old, 3600)
        scanner.scan(self.music, settle=True)  # records every folder's date
        new = self.music / "Artist - New"
        for n in (1, 2):
            _tone(new / f"0{n}.flac", f"T{n}", "New", n)
            _age(new / f"0{n}.flac", 3600)
        _image(new / "cover.png")
        at_art = []
        store = scanner._store_art

        def stored(album, digest, *rest):
            store(album, digest, *rest)
            at_art.append(scanner.grouping_count())

        with mock.patch.object(scanner, "_store_art", side_effect=stored):
            self.look(check=True)
        (art,) = [r["art_hash"] for r in database.query("SELECT art_hash FROM albums WHERE title = 'New'")]
        self.assertTrue(art, "the folder image is the cover")
        self.assertTrue(at_art)
        self.assertGreater(scanner.grouping_count(), max(at_art), "the page reloads its list once the cover is made")
        self.assertEqual(scanner.arriving_folders(), set(), "nothing was being copied")
        self.complete.assert_called_once()  # album info, loudness, then the cover search: now, not at the next full scan

        self.complete.reset_mock()
        self.look(check=True)
        self.complete.assert_not_called()  # nothing new

    def test_a_cover_copied_after_the_tracks_reaches_the_page(self):
        f = self.music / "Artist - Album" / "01.flac"
        _tone(f, "One", "Album", 1)
        _age(f, 3600)
        scanner.scan(self.music, settle=True)
        self.assertEqual(database.query("SELECT art_hash FROM albums")[0]["art_hash"], "")
        before = scanner.grouping_count()
        _image(f.parent / "cover.jpg")
        self.look(check=True)
        self.assertTrue(database.query("SELECT art_hash FROM albums")[0]["art_hash"])
        self.assertGreater(scanner.grouping_count(), before, "no track changed, but the wall must show the cover")
        self.complete.assert_not_called()  # no music came in

    def test_the_next_disc_and_the_next_album_of_a_copy_are_found_without_the_folder_check(self):
        first = self.music / "Artist - Set" / "CD1" / "01.flac"
        first.parent.mkdir(parents=True)
        first.write_bytes(self.whole.read_bytes()[:300])
        scanner.scan(self.music, settle=True)
        self.assertEqual(scanner.arriving_folders(), {"Artist - Set/CD1"})
        disc2 = self.music / "Artist - Set" / "CD2" / "01.flac"
        _tone(disc2, "D2", "Set", 1)
        _age(disc2, 600)
        self.look()
        self.assertIn("Artist - Set/CD2/01.flac", self.tracks(), "the next disc, beside the one arriving")

        album = self.music / "Artist - Album" / "01.flac"
        album.parent.mkdir()
        album.write_bytes(self.whole.read_bytes()[:300])
        scanner._seen.clear()
        scanner._arriving.clear()
        scanner.scan(self.music, settle=True)  # a copy of several albums, the first one arriving
        nxt = self.music / "Artist - Next" / "01.flac"
        _tone(nxt, "N", "Next", 1)
        _age(nxt, 600)
        self.look()
        self.assertIn("Artist - Next/01.flac", self.tracks(), "the next album of the copy, beside the one arriving")

    def test_the_slow_work_waits_for_a_complete_album(self):
        f = self.music / "Artist - Album" / "01.flac"
        _tone(f, "One", "Album", 1)
        _age(f, 3600)
        scanner.scan(self.music, settle=True)
        ((aid, key),) = [(r["id"], r["key"]) for r in database.query("SELECT id, key FROM albums")]
        self.assertIn(aid, metadata.albums_to_fetch())
        self.assertIn(key, loudness._todo())
        self.assertEqual([a["id"] for a in covers.albums_without_cover()], [aid])
        with mock.patch.object(scanner, "arriving_album_ids", return_value={aid}):
            self.assertNotIn(aid, metadata.albums_to_fetch(), "album info: once complete")
            self.assertNotIn(key, loudness._todo(), "loudness: once complete")
            self.assertEqual(covers.albums_without_cover(), [], "the cover search: once complete (its image may come last)")
            with mock.patch.object(duplicates, "_albums", return_value=[{"id": aid, "title": "Album"}]):
                self.assertEqual(duplicates.find()["groups"], [], "not a duplicate while it arrives")
            with self.assertRaises(trash.RemoveError) as e:
                trash.plan(aid, aid + 1)
            self.assertEqual(e.exception.status, 409)

    def test_the_check_period_is_a_setting(self):
        self.assertEqual(scanner.check_minutes(), config.SCAN_CHECK_MIN)
        scanner.set_check_minutes(15)
        self.assertEqual((scanner.check_minutes(), scanner.state()["check_min"]), (15, 15))
        scanner.set_check_minutes(0)
        self.assertEqual(scanner.check_minutes(), 0, "off")
        with self.assertRaises(ValueError):
            scanner.set_check_minutes(7)
        self.assertEqual(scanner.state()["arriving"], {"folders": 0, "albums": []})

    def test_no_folder_check_before_a_first_look(self):
        self.assertEqual(scanner._changed_folders(libraries.roots()), set(), "nothing to compare with yet")

    def rip(self, name, seconds=1.0):
        """A track without tags, as a finished copy with its old date."""
        path = self.music / name
        path.parent.mkdir(parents=True, exist_ok=True)
        with wave.open(str(path), "wb") as w:
            w.setparams((1, 2, 8000, 0, "NONE", ""))
            w.writeframes(bytes(int(16000 * seconds)))
        _age(path, 3600)

    def cue(self, name, titles, album="Orbits"):
        lines = [f'PERFORMER "Ada"\nTITLE "{album}"', *(f'FILE "{f}" WAVE\n  TITLE "{t}"\n  PERFORMER "Ada"' for f, t in titles.items())]
        (self.music / name).write_text("\n".join(lines))
        _age(self.music / name, 3600)

    def titles(self):
        return {r["path"].rpartition("/")[2]: (r["title"], r["album"]) for r in database.query("SELECT path, title, album FROM tracks")}

    def test_a_cue_sheet_that_comes_after_its_tracks(self):
        """The tracks read before it kept "01" and the folder's name, for good: one album became two."""
        self.rip("Seed/01.wav")
        scanner.scan(settle=True)
        self.rip("2001 - Trio/01.wav", 1.1)
        self.look(check=True)
        self.assertEqual(self.titles()["01.wav"][0], "01")
        self.cue("2001 - Trio/a.cue", {"01.wav": "Dawn", "02.wav": "Glass"})
        (self.music / "2001 - Trio/._a.cue").write_bytes(b"\0\5\x16\7")  # beside it, from macOS: the first by name
        self.rip("2001 - Trio/02.wav", 1.2)
        (self.music / "Seed/01.wav").unlink()
        self.look(check=True)
        self.assertEqual(self.titles(), {"01.wav": ("Dawn", "Orbits"), "02.wav": ("Glass", "Orbits")})
        self.assertEqual(len(database.query("SELECT id FROM albums")), 1)
        self.assertEqual(scanner.scan(settle=True)["probed"], 0, "read again once only")

    def test_another_cue_sheet_reads_the_tracks_again(self):
        self.rip("Trio/01.wav")
        self.cue("Trio/a.cue", {"01.wav": "Dwan"})
        scanner.scan(settle=True)
        self.cue("Trio/a.cue", {"01.wav": "Dawn, corrected"})
        self.assertEqual(scanner.scan(settle=True)["probed"], 1)
        self.assertEqual(self.titles()["01.wav"][0], "Dawn, corrected")

    def test_a_cue_sheet_that_cannot_be_read_takes_no_name_away(self):
        self.rip("Trio/01.wav")
        self.cue("Trio/a.cue", {"01.wav": "Dawn"})
        scanner.scan(settle=True)
        self.cue("Trio/a.cue", {"01.wav": "Dawn, corrected"})
        with mock.patch.object(Path, "read_bytes", side_effect=PermissionError):
            self.assertEqual(scanner.scan(settle=True)["probed"], 0)
        self.assertEqual(self.titles()["01.wav"][0], "Dawn")
        scanner.scan(settle=True)  # it can be read again, with the same date
        self.assertEqual(self.titles()["01.wav"][0], "Dawn, corrected")

    def test_a_cue_sheet_without_names_takes_none_away(self):
        self.rip("Trio/01.wav")
        self.cue("Trio/b.cue", {"01.wav": "Dawn"})
        scanner.scan(settle=True)
        self.cue("Trio/a.cue", {"01.wav": "...."}, "")  # the first by name
        scanner.scan(settle=True)
        self.assertEqual(self.titles()["01.wav"], ("Dawn", "Orbits"))
        (self.music / "Trio/a.cue").unlink()
        self.cue("Trio/b.cue", {"01.wav": ""}, "....")
        (self.music / "Trio/b.cue").write_text('FILE "01.wav" WAVE')
        scanner.scan(settle=True)
        self.assertEqual(self.titles()["01.wav"], ("Dawn", "Orbits"))

    def test_one_cue_sheet_that_cannot_be_read_does_not_hide_the_other(self):
        self.rip("Trio/01.wav")
        self.cue("Trio/a.cue", {"01.wav": "Dawn"})
        self.cue("Trio/b.cue", {"02.wav": "Glass"})
        real, refused = Path.read_bytes, mock.Mock(side_effect=PermissionError)
        with mock.patch.object(Path, "read_bytes", lambda p: refused(p) if p.name == "b.cue" else real(p)):
            scanner.scan(settle=True)
        self.assertEqual(self.titles()["01.wav"], ("Dawn", "Orbits"))

    def test_a_senseless_cue_sheet_never_stops_a_scan(self):
        self.rip("Trio/01.wav")
        scanner.scan(settle=True)
        self.cue("Trio/a.cue", {"01.wav": "Dawn"})
        with open(self.music / "Trio/a.cue", "a") as f:
            f.write(f"\n    INDEX {'9' * 5000} 00:00:00\n")
        self.rip("New/01.wav", 1.1)
        self.assertEqual(scanner.scan(settle=True)["files"], 2)
        self.assertEqual(self.titles_of("Trio"), ["Dawn"])
        self.cue("Trio/a.cue", {"01.wav": "Dawn, corrected"})
        self.rip("Newer/01.wav", 1.2)
        with mock.patch.object(tags, "read_cue", side_effect=ValueError("whatever")):
            self.assertEqual(scanner.scan(settle=True)["files"], 3)
        self.assertEqual(self.titles_of("Trio"), ["Dawn"], "it takes no name away")
        scanner.scan(settle=True)
        self.assertEqual(self.titles_of("Trio"), ["Dawn, corrected"])

    def titles_of(self, folder):
        return [r["title"] for r in database.query("SELECT title FROM tracks WHERE folder = ? ORDER BY path", (folder,))]

    @unittest.skipIf(os.geteuid() == 0, "root opens everything")
    def test_a_track_that_cannot_be_opened_for_a_while_gets_its_new_name_later(self):
        self.rip("Trio/01.wav")
        self.cue("Trio/a.cue", {"01.wav": "Dawn"})
        scanner.scan(settle=True)
        self.cue("Trio/a.cue", {"01.wav": "Dawn, corrected"})
        (self.music / "Trio/01.wav").chmod(0)
        for _ in range(scanner.CUE_TRIES + 1):
            scanner.scan(settle=True)
        self.assertEqual(self.titles_of("Trio"), ["Dawn"])
        (self.music / "Trio/01.wav").chmod(0o644)
        scanner.scan(settle=True)
        self.assertEqual(self.titles_of("Trio"), ["Dawn, corrected"])

    def test_a_damaged_track_is_not_read_at_every_scan_for_a_new_cue_sheet(self):
        self.rip("Trio/01.wav")
        self.cue("Trio/a.cue", {"01.wav": "Dawn"})
        scanner.scan(settle=True)
        self.cue("Trio/a.cue", {"01.wav": "Dawn, corrected"})
        with mock.patch.object(media, "about", return_value=None) as read:
            for _ in range(8):
                scanner.scan(settle=True)
        self.assertEqual(read.call_count, scanner.CUE_TRIES)
        self.assertEqual(self.titles()["01.wav"][0], "Dawn")

    def test_a_track_that_was_not_read_again_does_not_hold_up_the_others(self):
        for f in ("01.wav", "02.wav"):
            self.rip(f"Trio/{f}")
        self.cue("Trio/a.cue", {"01.wav": "Dawn", "02.wav": "Glass"})
        scanner.scan(settle=True)
        self.cue("Trio/a.cue", {"01.wav": "Dawn, corrected", "02.wav": "Glass, corrected"})
        real = scanner._probe_one
        with mock.patch.multiple(scanner, _probe_one=lambda libs, p, *a: None if "02" in p else real(libs, p, *a), _opens=lambda rel, libs: False):
            scanner.scan(settle=True)
        with mock.patch.object(scanner, "_probe_one", side_effect=real) as read:
            scanner.scan(settle=True)
            scanner.scan(settle=True)
        self.assertEqual([c.args[1] for c in read.call_args_list], ["Trio/02.wav"])
        self.assertEqual({t for t, _ in self.titles().values()}, {"Dawn, corrected", "Glass, corrected"})

    def test_file_names_that_say_much_do_not_hide_the_album_of_a_cue_sheet(self):
        self.rip("2001 - Trio/01 - Ada - Dawn.wav")
        scanner.scan(settle=True)
        self.cue("2001 - Trio/a.cue", {"01 - Ada - Dawn.wav": "Dawn"}, "Orbits (Live)")
        scanner.scan(settle=True)
        self.assertEqual(list(self.titles().values()), [("Dawn", "Orbits (Live)")])

    def test_a_cue_sheet_for_each_disc_in_one_folder(self):
        self.rip("Trio/2-01.wav")
        self.cue("Trio/CD2.cue", {"2-01.wav": "Glass"})
        scanner.scan(settle=True)
        self.rip("Trio/1-01.wav")
        self.cue("Trio/CD1.cue", {"1-01.wav": "Dawn"})
        scanner.scan(settle=True)
        self.assertEqual(self.titles(), {"1-01.wav": ("Dawn", "Orbits"), "2-01.wav": ("Glass", "Orbits")})

    def test_an_update_reads_only_what_a_cue_sheet_can_name(self):
        """The first scan that looks at cue sheets: a library full of them is not read anew."""
        _tone(self.music / "Tagged/01.flac", "One", "Album", 1)
        _age(self.music / "Tagged/01.flac", 3600)
        self.cue("Tagged/a.cue", {"01.flac": "Another"})
        self.rip("Split/01.wav")
        self.cue("Split/a.cue", {"01.wav": "Dawn"})
        scanner.scan(settle=True)
        with database.lock():
            database.conn().execute("UPDATE tracks SET title = '01', artist = '', album = 'Split' WHERE path = 'Split/01.wav'")
            database.conn().execute("UPDATE tracks SET cue = ''")
            database.conn().commit()
        self.assertEqual(scanner.scan(settle=True)["probed"], 1)
        self.assertEqual({t for t, _ in self.titles().values()}, {"One", "Dawn"})
        self.assertEqual(scanner.scan(settle=True)["probed"], 0)

    def test_music_whose_name_begins_with_a_dot(self):
        """An album called "...And More" and an artist called ".38 Something" were taken for hidden folders and never shown."""
        names = ("Artist/...And More/01.flac", ".38 Something/Album/01.flac", "Artist/Album/...Once More.flac")
        hidden = ("Artist/Album/._...Once More.flac", "Artist/Album/.01.part.flac.x", ".wax-trash/2026/01.flac", ".hidden/01.flac", ".Trashes/01.flac")
        for n, name in enumerate((*names, *hidden), 1):
            _tone(self.music / name, f"T{n}", f"A{n}", n) if name.endswith(".flac") else (self.music / name).write_bytes(b"x")
            _age(self.music / name, 3600)
        _image(self.music / "Artist/...And More/...front.jpg")
        scanner.scan(self.music, settle=True)
        self.assertEqual(sorted(self.tracks()), sorted(names), "a full scan")
        self.assertTrue(database.query("SELECT art_hash FROM albums WHERE title = 'A1'")[0]["art_hash"], "its cover too")
        _tone(self.music / "Artist/...Later/..One.flac", "Later", "Later", 1)
        _age(self.music / "Artist/...Later/..One.flac", 3600)
        self.look(check=True)
        self.assertEqual(sorted(self.tracks()), sorted([*names, "Artist/...Later/..One.flac"]), "the folder check")

    def test_a_name_that_is_not_text_is_left_out_and_said(self):
        """A name in Latin-1 (an old system's, kept by Linux) reached the database, which refuses it: the scan stopped there,
        and no music was found at all."""
        _tone(self.music / "Artist - Album" / "01.flac", "One", "Album", 1)
        real_walk, real_scandir = os.walk, os.scandir
        odd = "caf\udce9.flac"  # as Python gives b"caf\xe9.flac" back

        def walk(top, **k):
            for folder, dirs, files in real_walk(top, **k):
                yield folder, [*dirs, "\udce9t\udce9"] if Path(folder) == Path(top) else dirs, [*files, odd]

        with mock.patch.object(scanner.os, "walk", walk):
            changes = scanner.scan()
        self.assertEqual(self.tracks(), ["Artist - Album/01.flac"])
        self.assertEqual(changes["odd_names"], 3, "two files, a folder")
        self.assertIn("names are not valid text", scanner.state()["error"])

        entry = mock.Mock(is_file=lambda: True, is_dir=lambda **_: False)
        entry.name = odd
        listed = mock.MagicMock(__enter__=lambda s: [*real_scandir(self.music / "Artist - Album"), entry])
        with mock.patch.object(scanner.os, "scandir", lambda p: listed):
            self.assertEqual(list(scanner._list_folders(libraries.roots(), [], {"Artist - Album"}, set())), ["Artist - Album/01.flac"])

    def test_a_damaged_file_is_said_and_not_read_again_until_it_changes(self):
        album = self.music / "Artist - Album"
        _tone(album / "01.flac", "One", "Album", 1)
        (album / "02.wav").write_bytes(b"")
        with mock.patch.object(scanner, "_probe_one", side_effect=scanner._probe_one) as read:
            changes = scanner.scan()
            self.assertEqual((changes["damaged"], self.tracks()), (1, ["Artist - Album/01.flac"]))
            self.assertRegex(scanner.state()["error"], r"^1 file could not be read, empty or damaged: .*Artist - Album/02\.wav$")
            self.assertEqual(read.call_count, 2)
            scanner.scan()
            self.look(check=True)
            self.assertEqual(read.call_count, 2, "not read again")
            self.assertIn("02.wav", scanner.state()["error"], "still said")
            _tone(album / "02.wav", "Two", "Album", 2)
            scanner.scan()
        self.assertEqual(len(self.tracks()), 2)
        self.assertEqual(scanner.state()["error"], "")
        (album / "03.flac").write_bytes(b"no music")
        with mock.patch.object(media.shutil, "which", return_value=None):
            scanner.scan()
        self.assertEqual(scanner._damaged, {}, "without ffprobe nothing is known about it")
        scanner.scan()
        (album / "03.flac").unlink()
        scanner.scan()
        self.assertEqual((scanner._damaged, scanner.state()["error"]), ({}, ""))

    def test_a_file_that_seemed_damaged_is_tried_again_a_few_times(self):
        """The disk had a short fault: the file opens, but gave no music. No date tells that it is over."""
        album = self.music / "Artist - Album"
        _tone(album / "01.flac", "One", "Album", 1)
        _tone(album / "02.flac", "Two", "Album", 2)
        for f in album.iterdir():
            _age(f, 3600)
        real, fault = scanner._probe_one, lambda libs, p, *a: None if p.endswith("02.flac") else real(libs, p, *a)

        def due():
            scanner._tries.update({p: (n, at - scanner.TRIES_AGAIN[min(n, 2)]) for p, (n, at) in scanner._tries.items()})

        with mock.patch.object(scanner, "_probe_one", side_effect=fault):
            scanner.scan()
        self.assertEqual(len(self.tracks()), 1)
        self.look(check=True)
        self.assertEqual(len(self.tracks()), 1, "not at once")
        due()
        self.look(check=True)
        self.assertEqual((len(self.tracks()), scanner._damaged, scanner._tries), (2, {}, {}))

        broken = album / "03.wav"
        broken.write_bytes(b"")
        _age(broken, 3600)
        with mock.patch.object(scanner, "_probe_one", side_effect=real) as read:
            scanner.scan()
            for look in (scanner.scan, lambda: self.look(check=True)) * 4:  # the full scan tries it too
                due()
                look()
                look()
            self.assertEqual(read.call_count, 1 + len(scanner.TRIES_AGAIN), "then it is damaged")
            self.assertIn("03.wav", scanner.state()["error"])
            _age(broken, 1800)
            scanner.scan()
            self.assertEqual(scanner._tries["Artist - Album/03.wav"][0], 0, "another file: from the start")

    def test_a_file_that_seemed_damaged_and_goes_is_not_looked_for_without_end(self):
        album = self.music / "Artist - Album"
        for n in (1, 2, 3):
            _tone(album / f"0{n}.flac", str(n), "Album", n)
            _age(album / f"0{n}.flac", 3600)
        real = scanner._probe_one
        with mock.patch.object(scanner, "_probe_one", side_effect=lambda libs, p, *a: real(libs, p, *a) if "01" in p else None):
            scanner.scan()
        self.assertEqual(len(scanner._tries), 2)
        scanner._tries.update(dict.fromkeys(scanner._tries, (0, 0.0)))
        (album / "02.flac").unlink()
        with mock.patch.object(scanner, "_probe_one", return_value=None), mock.patch.object(scanner, "_opens", return_value=False):
            self.look(check=True)
            self.assertEqual((scanner._tries, list(scanner._lost)), ({}, ["Artist - Album/03.flac"]), "one is gone, one nobody may read now")
            scanner._lost.update(dict.fromkeys(scanner._lost, time.time() - 2 * scanner.HOLD_MOST))
            self.look(check=True)
            with mock.patch.object(scanner, "scan", side_effect=scanner.scan) as scan:
                self.look(check=True)
                self.look(check=True)
            scan.assert_not_called()

    def test_a_file_put_back_as_it_was_is_not_damaged_any_more(self):
        file = self.music / "Artist - Album" / "01.wav"
        _tone(file, "1", "Album", 1)
        _age(file, 3600)
        scanner.scan()
        good, when = file.read_bytes(), file.stat()
        file.write_bytes(b"")
        _age(file, 1800)
        scanner.scan()
        self.assertEqual(list(scanner._tries), ["Artist - Album/01.wav"])
        file.write_bytes(good)
        os.utime(file, ns=(when.st_atime_ns, when.st_mtime_ns))
        scanner._tries["Artist - Album/01.wav"] = 0, 0.0
        self.look(check=True)
        self.assertEqual((scanner._tries, scanner._damaged), ({}, {}))
        self.assertEqual(len(database.query("SELECT 1 FROM tracks")), 1)

    def test_a_folder_check_that_fails_looks_again(self):
        _tone(self.music / "Artist - Album" / "01.flac", "One", "Album", 1)
        scanner.scan()
        _tone(self.music / "Artist - New" / "01.flac", "One", "New", 1)
        _age(self.music / "Artist - New" / "01.flac", 60)
        with mock.patch.object(scanner, "_list_folders", side_effect=OSError("away")), self.assertRaises(OSError):
            self.look(check=True)
        self.look(check=True)
        self.assertEqual(len(self.tracks()), 2)

    def test_a_new_album_is_told_of_though_its_cover_fails(self):
        _tone(self.music / "Artist - Album" / "01.flac", "One", "Album", 1)
        scanner.scan()
        _tone(self.music / "Artist - New" / "01.flac", "One", "New", 1)
        _age(self.music / "Artist - New" / "01.flac", 60)
        before = scanner.grouping_count()
        with mock.patch.object(scanner, "refresh_art", side_effect=OSError("disk full")), self.assertRaises(OSError):
            self.look(check=True)
        self.look(check=True)  # nothing is new for this one
        self.assertEqual(len(database.query("SELECT id FROM albums")), 2)
        self.assertGreater(scanner.grouping_count(), before, "it is in the library: open pages must hear of it")

    def test_a_file_that_comes_while_its_folder_is_listed_is_found_by_the_next_check(self):
        album = self.music / "Artist - Album"
        _tone(album / "01.flac", "One", "Album", 1)
        for p in (album / "01.flac", album, self.music):
            _age(p, 600)
        scandir = os.scandir

        def comes_after(path="."):
            entries = scandir(path)
            if Path(path) != album or (album / "02.flac").exists():
                return entries
            with entries:
                listed = list(entries)
            shutil.copy(self.whole, album / "02.flac")  # just after the list was made
            _age(album / "02.flac", 600)
            return _Listed(listed)

        with mock.patch.object(scanner.os, "scandir", comes_after):
            scanner.scan(settle=True)
        self.assertEqual(len(self.tracks()), 1)
        self.look(check=True)
        self.assertEqual(len(self.tracks()), 2)

    def test_music_behind_a_link_to_a_folder_stays_out(self):
        _tone(self.music / "Artist - Album" / "01.flac", "One", "Album", 1)
        away = Path(self.tmp.name) / "away"
        _tone(away / "01.flac", "One", "Away", 1)
        _age(away / "01.flac", 600)
        (self.music / "Link").symlink_to(away, target_is_directory=True)
        scanner.scan()
        for _ in range(2):
            self.look(check=True)
            self.assertEqual(self.tracks(), ["Artist - Album/01.flac"])

    def test_a_file_that_could_not_be_read_in_a_folder_check_is_tried_at_the_next(self):
        _tone(self.music / "Artist - Album" / "01.flac", "One", "Album", 1)
        scanner.scan()
        new = self.music / "Artist - New" / "01.flac"
        _tone(new, "One", "New", 1)
        _age(new, 600)
        before = scanner.grouping_count()
        with mock.patch.object(media, "about", return_value=None), mock.patch.object(scanner, "_opens", return_value=False):  # the share stops answering
            self.look(check=True)
        self.assertEqual((len(self.tracks()), scanner.grouping_count()), (1, before), "nothing came, and no page loads its list again for nothing")
        self.look(check=True)
        self.assertEqual(len(self.tracks()), 2)

    def test_a_file_that_could_not_be_read_in_a_full_scan_is_tried_by_the_next_check(self):
        new = self.music / "Artist - New" / "01.flac"
        _tone(new, "One", "New", 1)
        with mock.patch.object(media, "about", return_value=None), mock.patch.object(scanner, "_opens", return_value=False):
            scanner.scan()
        _age(new, 600)
        self.look(check=True)
        self.assertEqual(len(self.tracks()), 1)

    def test_a_file_nobody_may_read_is_left_to_the_full_scan_after_an_hour(self):
        _tone(self.music / "Artist - Album" / "01.flac", "One", "Album", 1)
        scanner.scan()
        new = self.music / "Artist - New" / "01.flac"
        _tone(new, "One", "New", 1)
        _age(new, 600)
        before = scanner.grouping_count()
        with mock.patch.object(scanner, "_probe_one", return_value=None) as read, mock.patch.object(scanner, "_opens", return_value=False):
            for tried in (1, 2):
                self.look(check=True)
                self.assertEqual((read.call_count, scanner.grouping_count()), (tried, before))
            scanner._lost["Artist - New/01.flac"] -= scanner.HOLD_MOST
            self.look(check=True)
            self.look(check=True)
            self.assertEqual(read.call_count, 3, "tried a last time")
        scanner.scan()
        self.assertEqual((len(self.tracks()), scanner._lost), (2, {}))

    def test_a_folder_gone_between_its_date_and_its_list_is_looked_at_by_the_next_check(self):
        for name in ("Album", "Other"):
            _tone(self.music / name / "01.flac", "One", name, 1)
        scandir = os.scandir

        def away(path="."):
            if str(path).endswith("Other"):
                raise FileNotFoundError(2, "gone", str(path))
            return scandir(path)

        with mock.patch.object(scanner.os, "scandir", away):
            scanner.scan()
        self.assertEqual(len(self.tracks()), 1)
        for f in self.music.rglob("*.flac"):
            _age(f, 600)
        self.look(check=True)
        self.assertEqual(len(self.tracks()), 2)

    def test_a_folder_that_could_not_be_listed_in_a_folder_check_is_listed_at_the_next(self):
        _tone(self.music / "Artist - Album" / "01.flac", "One", "Album", 1)
        scanner.scan()
        new = self.music / "Artist - New" / "01.flac"
        _tone(new, "One", "New", 1)
        _age(new, 600)

        def times_out(libs, missing, folders, unread, *rest):
            unread.update(folders)
            return {}

        with mock.patch.object(scanner, "_list_folders", times_out):
            self.look(check=True)
        self.look(check=True)
        self.assertEqual(len(self.tracks()), 2)

    def test_regrouping_writes_only_what_changes(self):
        for n in (1, 2, 3):
            _tone(self.music / f"Artist - {n}" / "01.flac", "One", str(n), 1)
        scanner.scan()
        c = database.conn()
        before = c.total_changes
        scanner.rebuild_albums()
        self.assertEqual(c.total_changes - before, 0)
        c.execute("UPDATE tracks SET album = 'Other' WHERE path LIKE 'Artist - 2/%'")
        c.commit()
        scanner.rebuild_albums()
        self.assertEqual(sorted(r["title"] for r in database.query("SELECT title FROM albums")), ["1", "3", "Other"])

    def test_one_file_that_fails_does_not_stop_the_scan(self):
        for n in (1, 2):
            _tone(self.music / "Artist - Album" / f"0{n}.flac", f"T{n}", "Album", n)
        real = scanner._probe_one

        def probe(libs, vpath, *a):
            if vpath.endswith("01.flac"):
                raise RuntimeError("not expected")
            return real(libs, vpath, *a)

        with mock.patch.object(scanner, "_probe_one", probe):
            scanner.scan()
        self.assertEqual(self.tracks(), ["Artist - Album/02.flac"])


class VanishingShareTest(unittest.TestCase):
    """A share that goes away must not empty the library (2026-12-16: 16,269 of 16,291 tracks left it)."""

    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        root = Path(self.tmp.name)
        self.music, self.away = root / "music", root / "away"
        saved = (config.MUSIC_DIR, config.ART_DIR, config.METADATA_ONLINE, renderers.SETTINGS_FILE)

        def restore():
            config.MUSIC_DIR, config.ART_DIR, config.METADATA_ONLINE, renderers.SETTINGS_FILE = saved
            NewMusicTest.clear()
            scanner._dirs.clear()
            scanner._doubt = {}
            scanner._trigger.clear()

        self.addCleanup(restore)
        config.MUSIC_DIR, config.ART_DIR, config.METADATA_ONLINE, renderers.SETTINGS_FILE = self.music, root / "art", False, root / "settings.json"
        config.ART_DIR.mkdir()
        for a in range(10):
            (self.music / f"Album {a}").mkdir(parents=True)
            for t in range(12):
                f = self.music / f"Album {a}" / f"{t:02}.flac"
                f.write_bytes(b"x")
                _age(f, 3600)
        database.connect(root / "library.db", root / "user.db")

        def probe(libs, vpath, *_):
            return {f: "" for f in scanner.TRACK_FIELDS} | {"title": vpath, "album": vpath.split("/")[0], "artist": "X"} | dict.fromkeys(
                ("track_no", "disc_no", "year", "duration", "sample_rate", "bits", "channels", "has_art"), 0
            )  # fmt: skip

        p = mock.patch.object(scanner, "_probe_one", probe)
        p.start()
        self.addCleanup(p.stop)
        self.clock = time.time()
        p = mock.patch.object(scanner.time, "time", lambda: self.clock)
        p.start()
        self.addCleanup(p.stop)
        scanner._doubt = {}
        scanner.scan(settle=True)
        self.assertEqual(self.count(), 120)

    def count(self):
        return database.counts()["tracks"]

    def look(self):
        scanner.watch_step(libraries.roots(), True)

    def scan_fails(self):
        with self.assertRaises(FileNotFoundError):
            scanner.scan(settle=True)

    def test_gone_while_the_folder_check_reads_it(self):
        real = scanner._list_folders

        def unmounted_meanwhile(*args):
            self.music.rename(self.away)
            return real(*args)

        folder_dates = scanner._folder_dates
        with mock.patch.object(scanner, "_folder_dates", lambda libs: {".": 0.0} if folder_dates(libs) else {}):
            with mock.patch.object(scanner, "_list_folders", unmounted_meanwhile), self.assertRaises(FileNotFoundError):
                self.look()
        self.assertEqual(self.count(), 120)
        self.away.rename(self.music)
        self.assertEqual(scanner.scan(settle=True)["removed"], 0)

    def test_an_empty_mount_point(self):
        self.music.rename(self.away)
        self.music.mkdir()  # what Docker makes for a volume that is not there
        self.scan_fails()
        self.clock += 3600
        self.scan_fails()
        self.look()
        self.assertEqual(self.count(), 120)
        self.assertIn("not available or empty", scanner.state()["error"])

    def test_a_folder_that_cannot_be_read_keeps_its_tracks(self):
        scandir = os.scandir

        def broken(path="."):
            if str(path).endswith("Album 3"):
                raise TimeoutError(60, "Operation timed out", str(path))
            return scandir(path)

        with mock.patch.object(scanner.os, "scandir", broken):
            self.assertEqual(scanner.scan(settle=True)["removed"], 0)
            self.assertEqual(scanner.scan(settle=True, folders={"Album 3"})["removed"], 0)
        self.assertEqual(self.count(), 120)

    def test_many_gone_at_once_are_looked_for_twice(self):
        for a in range(1, 10):
            (self.music / f"Album {a}").rename(self.music.parent / f"Album {a}")
        self.look()
        self.assertEqual(self.count(), 120, "the folder check leaves it to the full scan")
        self.assertTrue(scanner._trigger.is_set(), "asked for at once")
        self.assertEqual(scanner.scan(settle=True)["unsure"], 108)
        self.assertEqual(scanner.scan(settle=True)["unsure"], 108, "too soon to agree")
        self.assertEqual(self.count(), 120)
        self.assertIn("looked for again", scanner.state()["error"])
        (self.music.parent / "Album 1").rename(self.music / "Album 1")  # some come back
        self.clock += scanner.SCAN_RETRY
        self.assertEqual(scanner.scan(settle=True)["removed"], 96)
        self.assertEqual((self.count(), scanner.state()["error"]), (24, ""))

    def test_a_folder_taken_out_of_the_settings_leaves_at_once(self):
        other = self.music.parent / "other"
        shutil.copytree(self.music, other)
        for f in other.rglob("*.flac"):
            _age(f, 3600)
        root = libraries.add(str(other))
        scanner.scan(settle=True)
        self.assertEqual(self.count(), 240)
        libraries.remove(root.name)
        self.assertEqual(scanner.scan(settle=True)["removed"], 120)

    def test_one_album_deleted_leaves_at_once(self):
        shutil.rmtree(self.music / "Album 4")
        self.look()
        self.assertEqual(self.count(), 108)


class MissingFolderTest(unittest.TestCase):
    def test_a_failed_scan_is_tried_again_soon(self):
        """The server started before the share was mounted: scanned within a minute of its return, not at the hourly scan."""

        class Stop(BaseException):
            pass

        for interval, then in ((60, 3600), (0, None)):
            clock, scans = [1000.0], []

            def scan(settle, clock=clock, scans=scans):
                scans.append(clock[0] - 1000)
                if len(scans) < 4:
                    raise FileNotFoundError("music folder not found: /x")
                return {}

            def wait(timeout, clock=clock):
                clock[0] += timeout
                if clock[0] > 1000 + 2 * 3600:
                    raise Stop

            trigger = mock.Mock(wait=wait, is_set=lambda: False)
            with mock.patch.object(scanner, "scan", scan), mock.patch.object(scanner, "_trigger", trigger), mock.patch.object(scanner, "_arrivals_changed"):
                with mock.patch.object(scanner, "check_minutes", return_value=0), mock.patch.object(scanner.time, "time", lambda clock=clock: clock[0]):
                    with mock.patch.object(scanner.threading, "Thread") as thread:
                        scanner.start_background(interval)
                    with self.assertRaises(Stop):
                        thread.call_args.kwargs["target"]()
            self.assertEqual(scans[:4], [0, 60, 120, 180])
            self.assertEqual(scans[4:5], [180 + then] if then else [], "then at its usual pace (0: never by itself)")


class ScanEdgesTest(unittest.TestCase):
    """What the scan makes of files and folders that cannot be looked at, without making any music."""

    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name).resolve()
        self.libs = libraries.single(self.root)
        for p in (
            mock.patch.object(renderers, "SETTINGS_FILE", self.root / "settings.json"),
            mock.patch.object(scanner, "_dirs", {}),
            mock.patch.object(scanner, "_arriving", {}),
            mock.patch.object(scanner, "_seen", {}),
        ):
            p.start()
            self.addCleanup(p.stop)
        database.connect(self.root / "library.db", self.root / "user.db")
        self.addCleanup(self.close)

    def close(self):
        database.conn().close()
        database._conn = None

    def put(self, path):
        f = self.root / path
        f.parent.mkdir(parents=True, exist_ok=True)
        f.write_bytes(b"x")
        return f

    def failing_stat(self, name, fault):
        real = Path.stat

        def stat(p, *a, **k):
            if p.name == name:
                raise fault
            return real(p, *a, **k)

        return mock.patch.object(Path, "stat", stat)

    def test_a_file_that_cannot_be_looked_at_is_unread_not_gone(self):
        self.put("A/1.flac")
        self.put("A/2.flac")
        for fault, expected in ((PermissionError(13, "no", str(self.root / "A/2.flac")), {"A/2.flac"}), (FileNotFoundError(2, "gone"), set())):
            unread = set()
            with self.failing_stat("2.flac", fault):
                found = scanner.walk(self.root, unread=unread)
            self.assertEqual((sorted(found), unread), (["A/1.flac"], expected))

    def test_the_formats_as_they_are_said(self):
        label = scanner._format_label
        self.assertEqual(label({"codec": "aac", "sample_rate": 44100, "bits": 0}), "AAC")
        self.assertEqual(label({"codec": "dsd_lsbf", "sample_rate": 0, "bits": 0}), "DSD")
        self.assertEqual(label({"codec": "", "sample_rate": 0, "bits": 0}), "")
        self.assertEqual(label({"codec": "flac", "sample_rate": 44100, "bits": 16}), "FLAC 16/44.1")
        self.assertEqual(label({"codec": "vorbis", "sample_rate": 48000, "bits": 0}), "VORBIS 48")

    def test_a_track_of_no_known_folder_is_not_read(self):
        with mock.patch.object(scanner.media, "about") as about:
            self.assertIsNone(scanner._probe_one(self.libs, "@gone/a.flac", {}, threading.Lock()))
        about.assert_not_called()
        self.assertFalse(scanner._opens("@gone/a.flac", self.libs))
        with mock.patch.object(scanner.media, "reads_tags", return_value=True):
            self.assertFalse(scanner._opens("missing.flac", self.libs))
            self.put("a.flac")
            self.assertTrue(scanner._opens("a.flac", self.libs))

    def test_a_track_not_known_before_replaces_no_loudness(self):
        self.assertEqual(scanner._other_sound("new.flac", {"duration": 1, "codec": "flac", "sample_rate": 1, "bits": 1}), "")

    def test_names_in_the_main_folder_that_begin_with_an_at_sign(self):
        self.assertEqual(scanner._join(".", "@x"), "@/@x")
        self.assertEqual(scanner._join(".", "a"), "a")
        self.assertEqual(scanner._join("f", "@x"), "f/@x")

    def test_a_sheet_that_is_not_wanted_or_not_there_is_not_noted(self):
        cues = {}
        scanner._note_cue(None, "A", "a.cue", self.root / "a.cue")
        scanner._note_cue(cues, "A", "a.cue", self.root / "gone.cue")
        scanner._note_cue(cues, "A", "bad\udce9.cue", self.put("b.cue"))
        scanner._note_cue(cues, "A", "d.cue", self.root)
        self.assertEqual(cues, {})

    def test_tracks_of_a_folder_that_left_are_not_read_for_a_sheet(self):
        rows = [{"path": "@gone/a.flac", "folder": "@gone", "cue": "x"}]
        self.assertEqual(scanner._other_cue(self.libs, rows, {"@gone": "y"}, {}), [])
        self.assertEqual(scanner._other_cue(self.libs, [], {}, {}), [])

    def test_a_folder_listed_with_a_file_that_cannot_be_looked_at(self):
        entry = mock.Mock()
        entry.name, entry.path = "1.flac", str(self.put("A/1.flac"))
        entry.is_file.return_value = True
        for fault, expected in ((PermissionError(), {"A/1.flac"}), (FileNotFoundError(), set())):
            entry.stat.side_effect = fault
            unread = set()
            with mock.patch.object(scanner.os, "scandir", return_value=_Listed([entry])):
                self.assertEqual(scanner._list_folders(self.libs, [], {"A"}, unread), {})
            self.assertEqual(unread, expected)
        self.assertEqual(scanner._list_folders(self.libs, [], {"@gone/A"}, set()), {})

    def test_the_dates_of_folders_leave_out_a_missing_music_folder(self):
        self.put("A/1.flac")
        libs = [*self.libs, libraries.Root("x", self.root / "away", "x")]
        self.assertEqual(sorted(scanner._folder_dates(libs)), [".", "A"])

    def test_the_first_look_has_nothing_to_compare_with_then_new_and_gone_are_seen(self):
        self.put("A/1.flac")
        self.assertEqual(scanner._changed_folders(self.libs), set())
        self.put("B/1.flac")
        shutil.rmtree(self.root / "A")
        self.assertEqual(scanner._changed_folders(self.libs), {".", "A", "B"})

    def test_new_folders_beside_an_arriving_one_are_looked_at(self):
        self.put("Artist/CD1/1.flac")
        self.put("Artist/CD2/extra/1.flac")
        self.put("Artist/CD2/.hidden/1.flac")
        scanner._dirs.update({".": 1.0, "Artist": 1.0})
        with mock.patch.object(scanner, "arriving_folders", return_value={"Artist/CD1", "@gone/x", "Away"}):
            got = scanner._around_arrivals(self.libs)
        self.assertEqual(got, {"Artist/CD1", "@gone/x", "Away", "Artist/CD2", "Artist/CD2/extra"})
        self.assertIn("Artist/CD2", scanner._dirs)

    def test_a_check_that_could_not_read_looks_again(self):
        with (
            mock.patch.object(scanner, "_around_arrivals", return_value={"A"}),
            mock.patch.object(scanner, "scan", side_effect=OSError("share")),
            self.assertRaises(OSError),
        ):
            scanner.watch_step(self.libs, False)
        self.assertEqual(scanner._dirs, {"A": -1.0})

    def album_row(self):
        with database.lock():
            database.conn().execute("INSERT INTO albums (id, key, title, artist, folder, art_hash) VALUES (1, 'k', 'T', 'A', '.', 'old')")
            database.conn().commit()

    def test_a_cover_whose_source_went_meanwhile(self):
        self.album_row()
        gone = self.root / "cover.jpg"
        with mock.patch.object(scanner, "_art_source", return_value=gone), mock.patch.object(scanner.art, "make_thumbnails", return_value="new") as make:
            self.assertEqual(scanner.refresh_art(self.libs, progress=False), 0, "left for another scan")
            make.assert_not_called()
            with mock.patch.object(libraries, "roots", return_value=self.libs):
                self.assertEqual(scanner.refresh_album_art(1), "new")
                self.assertEqual(scanner.refresh_album_art(99), "")
        row = database.query("SELECT art_hash, art_src_mtime FROM albums")[0]
        self.assertEqual((row["art_hash"], row["art_src_mtime"]), ("new", 0.0))

    def test_an_album_of_a_folder_that_left_has_no_picture_to_take(self):
        self.assertIsNone(scanner._art_source(self.libs, {"id": 1, "folder": "@gone/x"}))

    def test_a_finished_copy_wakes_the_slow_work(self):
        with mock.patch.object(metadata, "request_pass") as info, mock.patch.object(loudness, "wake") as loud:
            scanner._albums_complete()
        info.assert_called_once_with()
        loud.assert_called_once_with()


class ScanDecisionsTest(unittest.TestCase):
    """What a scan keeps, drops and reads again. The files are empty: what their tags say is given here."""

    class Stop(BaseException):
        pass

    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.base = Path(tmp.name).resolve()
        self.music = self.base / "music"
        self.music.mkdir()
        self.tags, self.damaged = {}, set()
        for p in (
            mock.patch.object(config, "MUSIC_DIR", self.music),
            mock.patch.object(config, "MUSIC_DIR_DISPLAY", str(self.music)),
            mock.patch.object(config, "ART_DIR", self.base / "art"),
            mock.patch.object(config, "METADATA_ONLINE", False),
            mock.patch.object(renderers, "SETTINGS_FILE", self.base / "settings.json"),
            mock.patch.object(scanner, "_doubt", {}),
            mock.patch.object(scanner.media, "about", self.about),
            mock.patch.object(scanner.media, "unplayed", return_value=""),
            mock.patch.object(scanner.media, "reads_tags", return_value=True),
            mock.patch.object(scanner.tags, "parse_probe", lambda data: data),
            *(mock.patch.object(scanner, n, {}) for n in ("_dirs", "_arriving", "_seen", "_damaged", "_tries", "_lost", "_held")),
        ):
            p.start()
            self.addCleanup(p.stop)
        scanner._trigger.clear()
        self.addCleanup(scanner._trigger.clear)
        (self.base / "art").mkdir()
        database.connect(self.base / "library.db", self.base / "user.db")
        self.addCleanup(self.close)

    def close(self):
        database.conn().close()
        database._conn = None

    def about(self, path):
        rel = path.relative_to(self.base).as_posix()
        if path.name in self.damaged:
            return None
        none = dict.fromkeys(scanner.TRACK_FIELDS, "") | dict.fromkeys(("track_no", "disc_no", "year", "duration", "sample_rate", "bits", "channels"), 0)
        return none | {"has_art": 0, "title": path.stem, "album": path.parent.name, "artist": "Artist"} | self.tags.get(rel, {})

    def put(self, path, old=3600):
        f = self.base / path
        f.parent.mkdir(parents=True, exist_ok=True)
        f.write_bytes(b"x")
        _age(f, old)
        return f

    def second_folder(self, name="nas", *files):
        (self.base / name).mkdir()
        for f in files:
            self.put(f"{name}/{f}")
        return libraries.add(str(self.base / name))

    def paths(self):
        return sorted(r["path"] for r in database.query("SELECT path FROM tracks"))

    def albums(self):
        return sorted(r["title"] for r in database.query("SELECT title FROM albums"))

    def sql(self, text, *values):
        with database.lock():
            database.conn().execute(text, values)
            database.conn().commit()

    def broken_listing(self, folder):
        scandir = os.scandir

        def broken(path="."):
            if Path(path) == folder:
                raise TimeoutError(60, "Operation timed out", str(path))
            return scandir(path)

        return mock.patch.object(os, "scandir", broken)

    # ── music folders that are not there ──

    def test_an_emptied_folder_keeps_its_tracks_and_is_named_one_that_never_had_any_is_not(self):
        self.put("music/A/1.flac")
        self.second_folder("nas", "B/1.flac")
        self.second_folder("spare")
        scanner.scan()
        self.assertEqual(scanner.state()["error"], "")
        shutil.rmtree(self.base / "nas" / "B")
        self.assertEqual(scanner.scan()["removed"], 0)
        self.assertEqual(scanner.state()["error"], f"not available, kept as is: {self.base / 'nas'}")
        (self.base / "nas").rmdir()
        self.assertEqual(scanner.scan()["removed"], 0, "away altogether: the same")
        self.assertEqual(len(self.paths()), 2)

    def test_a_music_folder_that_stops_answering_after_the_walk_began_keeps_its_tracks(self):
        self.put("music/1.flac")
        scanner.scan()
        scandir, tried = os.scandir, []

        def once(path="."):
            if Path(path) == self.music and not tried:
                tried.append(1)
                raise TimeoutError(60, "Operation timed out", str(path))
            return scandir(path)

        with mock.patch.object(os, "scandir", once):
            self.assertEqual(scanner.scan()["removed"], 0)
        self.assertEqual(self.paths(), ["1.flac"])

    def test_the_folder_check_of_an_away_music_folder_marks_it_for_another_look(self):
        self.put("music/A/1.flac")
        away = self.second_folder("nas", "B/1.flac")
        scanner.scan()
        shutil.rmtree(away.path)
        scanner._dirs.update({"A": 1.0, "@nas/B": 1.0})
        self.assertEqual(scanner.scan(folders={"A", "@nas/B"})["removed"], 0)
        self.assertEqual((scanner._dirs["A"], scanner._dirs["@nas/B"]), (1.0, -1.0))

    def test_the_folder_check_with_no_folder_takes_nothing_for_gone(self):
        self.put("music/1.flac").unlink()
        self.put("music/2.flac")
        scanner.scan()
        (self.music / "2.flac").unlink()
        self.assertEqual(scanner.scan(folders=set())["removed"], 0)
        self.assertEqual(self.paths(), ["2.flac"])

    def test_a_folder_check_forgets_only_what_it_looked_at(self):
        self.put("music/A/1.flac")
        self.put("music/B/1.flac")
        scanner.scan()
        for f in ("A/x.flac", "B/x.flac"):
            scanner._damaged[f] = (1.0, 1)
            self.sql("INSERT INTO left_out (path, kind, mtime, size) VALUES (?, 'M4A', 1, 1)", f)
        scanner.scan(folders={"A"})
        self.assertEqual(list(scanner._damaged), ["B/x.flac"])
        self.assertEqual(sorted(scanner._left_out()), ["B/x.flac"])
        with self.broken_listing(self.music / "B"):
            scanner.scan(folders={"B"})
        self.assertEqual((list(scanner._damaged), sorted(scanner._left_out())), (["B/x.flac"], ["B/x.flac"]), "not read: not gone")
        scanner.scan()
        self.assertEqual((scanner._damaged, scanner._left_out()), ({}, {}))

    # ── files that cannot be read, and cue sheets ──

    def test_the_damaged_files_are_named_five_at_most_after_any_other_warning(self):
        self.put("music/ok.flac")
        self.put("music/1.flac")
        self.damaged = {"1.flac"}
        scanner.scan()
        self.assertTrue(scanner.state()["error"].startswith("1 file could not be read"), scanner.state()["error"])
        self.assertNotIn("more", scanner.state()["error"])
        away = self.second_folder("nas", "B/far.flac")
        scanner.scan()
        shutil.rmtree(away.path)
        for n in range(2, 7):
            self.put(f"music/{n}.flac")
        self.damaged = {f"{n}.flac" for n in range(1, 7)}
        self.assertEqual(scanner.scan()["damaged"], 6)
        error = scanner.state()["error"]
        self.assertTrue(error.startswith("not available, kept as is:"), error)
        self.assertIn(". 6 files could not be read", error)
        self.assertTrue(error.endswith("and 1 more"), error)

    def test_names_that_are_not_text_are_counted_and_do_not_hide_another_warning(self):
        self.put("music/1.flac")
        self.put("music/bad1.flac")
        with mock.patch.object(libraries, "readable", lambda name: not name.startswith("bad")):
            self.assertEqual(scanner.scan()["odd_names"], 1)
            self.assertTrue(scanner.state()["error"].startswith("1 file or folder was left out: its name is"))
            self.put("music/bad2/1.flac")
            self.assertEqual(scanner.scan()["odd_names"], 2)
            self.assertTrue(scanner.state()["error"].startswith("2 files or folders were left out: their names are"))
            away = self.second_folder("nas", "B/1.flac")
            scanner.scan()
            shutil.rmtree(away.path)
            self.assertEqual(scanner.scan()["odd_names"], 2)
            self.assertTrue(scanner.state()["error"].startswith("not available"))

    def test_what_a_cue_sheet_said_is_remembered_only_when_it_said_all(self):
        self.put("music/A/1.flac")
        self.put("music/B/1.flac")
        (self.music / "A" / "a.cue").write_text('TITLE "Named"\nFILE "1.flac" WAVE\n  TRACK 01 AUDIO\n    TITLE "One"\n')
        (self.music / "B" / "b.cue").write_text("")
        scanner.scan()
        cues = {r["path"]: bool(r["cue"]) for r in database.query("SELECT path, cue FROM tracks")}
        self.assertEqual(cues, {"A/1.flac": True, "B/1.flac": False})

    def test_a_sheet_that_came_is_not_tried_on_a_track_that_is_read_anyway_gone_or_in_a_folder_still_arriving(self):
        for f in ("A/same", "A/changed", "A/gone", "B/same"):
            self.put(f"music/{f}.flac")
        scanner.scan()
        for f in "AB":
            (self.music / f / "a.cue").write_text('TITLE "T"\n')
        _age(self.music / "A" / "changed.flac", 1800)
        (self.music / "A" / "gone.flac").unlink()
        self.put("music/B/coming.flac", old=0)
        with mock.patch.object(scanner, "_other_cue", return_value=[]) as other:
            scanner.scan(settle=True)
        self.assertEqual([r["path"] for r in other.call_args.args[1]], ["A/same.flac"])

    def test_what_was_read_of_a_long_first_scan_is_kept_and_shown_on_the_way(self):
        for n in range(1001):
            (self.music / f"{n:04}.flac").write_bytes(b"x")
        real, last = scanner._probe_one, list(scanner.walk(self.music))[-1]

        def probe(libs, rel, *a):
            if rel == last:
                raise self.Stop
            return real(libs, rel, *a)

        with mock.patch.object(scanner, "_probe_one", probe), self.assertRaises(self.Stop):
            scanner.scan()
        self.assertEqual(len(self.paths()), 1000)
        self.assertEqual(self.albums(), ["music"], "albums before the end")

    def test_who_keeps_the_catalog_is_told_of_what_was_written_before_a_scan_broke_off(self):
        one = self.put("music/A/1.flac")
        scanner.scan()

        def told(fault, **scan):
            before = scanner.grouping_count()
            with mock.patch.object(*fault, side_effect=OSError("full")), contextlib.suppress(OSError):
                scanner.scan(**scan)
            return scanner.grouping_count() > before

        places = (scanner.moved, "follow_places")
        self.assertFalse(told(places), "nothing written")
        _age(one, 100)
        self.assertTrue(told(places), "a change")
        art = (scanner, "refresh_art")
        scanner.scan()
        self.assertFalse(told(art, folders={"A"}))
        _age(one, 200)
        self.assertTrue(told(art, folders={"A"}))
        one.unlink()
        self.assertTrue(told(art, folders={"A"}))
        with mock.patch.object(scanner.moved, "noted", return_value=True):
            self.assertTrue(told(art, folders={"A"}), "read by a scan that was stopped")

    # ── albums ──

    def test_a_track_beside_the_disc_folders_keeps_its_own_album(self):
        for f, album in (("CD1/1", "Set - CD1"), ("CD2/1", "Set - CD2"), ("bonus", "Extra")):
            self.put(f"music/Box/{f}.flac")
            self.tags[f"music/Box/{f}.flac"] = {"album": album}
        scanner.scan()
        self.assertEqual(self.albums(), ["Extra", "Set"])

    def test_a_disc_out_of_a_set_gets_its_id_back_only_if_it_had_one_and_it_is_free(self):
        for a in "ABC":
            self.put(f"music/{a}/1.flac")
        scanner.scan()
        rows = {r["title"]: r for r in database.query("SELECT id, key, title FROM albums")}
        for title, old_id in (("B", None), ("C", rows["A"]["id"])):
            self.sql("DELETE FROM albums WHERE key = ?", rows[title]["key"])
            self.sql(
                "INSERT INTO set_discs "
                "(disc_key, album_key, position, name, artist, year, genre, track_count, duration, format, added_at, title, folder, album_id)"
                " VALUES (?, 'set:9', 1, '', '', 0, '', 1, 1, '', 0, ?, ?, ?)",
                rows[title]["key"],
                title,
                title,
                old_id,
            )
        scanner.rebuild_albums()
        ids = {r["title"]: r["id"] for r in database.query("SELECT id, title FROM albums")}
        self.assertEqual(ids["A"], rows["A"]["id"])
        self.assertEqual(len(set(ids.values())), 3)

    def test_a_music_folder_is_not_the_name_of_its_untitled_discs(self):
        def titles(unit):
            return scanner._disc_folder_titles([{"folder": f"{unit}/CD{n}", "album": ""} for n in (1, 2)])

        self.assertEqual(titles("@nas"), {})
        self.assertEqual(titles("@nas/Box"), {"@nas/Box": "Box"})
        self.assertEqual(titles("Box"), {"Box": "Box"})

    def test_a_set_is_in_the_folder_of_all_its_discs_if_that_holds_nothing_else(self):
        folder = scanner._set_folder
        self.assertEqual(folder(["a", "b"], {"a": "@nas/A", "b": "@nas/B"}), "@nas/A", "a music folder is no place for a set")
        self.assertEqual(folder(["a", "b"], {"a": "@nas/X/A", "b": "@nas/X/B"}), "@nas/X")
        self.assertEqual(folder(["a", "b"], {"a": "A", "b": "B"}), "A")
        self.assertEqual(folder(["a", "b"], {"a": "X/A", "b": "X/B", "c": "X/C"}), "X/A")

    def test_a_title_that_is_only_a_disc_marking_stays(self):
        self.assertEqual(scanner.disc_set_title("(1)"), "(1)")
        self.assertEqual(scanner.strip_disc("((CD1)"), ("((CD1)", 1))

    # ── covers ──

    def test_a_disc_folder_of_a_music_folder_taken_out_has_no_picture(self):
        self.put("music/1.flac")
        scanner.scan()
        self.sql("UPDATE tracks SET folder = '@gone/CD1'")
        album = database.query("SELECT id FROM albums")[0]["id"]
        self.assertIsNone(scanner._art_source(libraries.roots(), {"id": album, "folder": "."}))
        self.assertFalse(scanner._folder_there("@gone/x", libraries.roots()))

    def test_a_cover_goes_where_it_belongs_and_counts_only_when_it_is_another(self):
        self.sql("INSERT INTO albums (id, key, title, artist, folder, art_hash) VALUES (1, 'k', 'T', 'A', '.', 'old')")
        self.sql(
            "INSERT INTO set_discs "
            "(disc_key, album_key, position, name, artist, year, genre, track_count, duration, format, added_at, title, folder, art_hash)"
            " VALUES ('d', 'set:1', 1, '', '', 0, '', 1, 1, '', 0, 'T', '.', 'old')"
        )
        before = scanner.covers_count()
        scanner._store_art({"id": 1}, "old")
        scanner._store_art({"id": 99}, "new")
        self.assertEqual(scanner.covers_count(), before)
        scanner._store_art({"disc_key": "d"}, "new")
        self.assertEqual(scanner.covers_count(), before + 1)
        self.assertEqual(database.query("SELECT art_hash FROM set_discs")[0]["art_hash"], "new")
        self.assertEqual(database.query("SELECT art_hash FROM albums")[0]["art_hash"], "old")

    def test_the_cover_of_a_set_is_the_pick_of_the_owner_but_an_automatic_one_gives_way_to_its_discs(self):
        self.sql("INSERT INTO albums (id, key, title, artist, folder, art_hash) VALUES (1, 'set:1', 'T', 'A', '.', '')")
        self.sql(
            "INSERT INTO set_discs "
            "(disc_key, album_key, position, name, artist, year, genre, track_count, duration, format, added_at, title, folder, art_hash)"
            " VALUES ('d', 'set:1', 1, '', '', 0, '', 1, 1, '', 0, 'T', '.', '')"
        )
        for disc, auto, shown, forgotten in (("", True, "picked", False), ("disc", True, "disc", True), ("disc", False, "picked", False)):
            self.sql("UPDATE set_discs SET art_hash = ?", disc)
            with mock.patch.object(covers, "chosen_digests", return_value={"set:1": ("picked", auto)}), mock.patch.object(covers, "forget_auto") as forget:
                scanner.set_covers()
            got = database.query("SELECT art_hash FROM albums")[0]["art_hash"]
            self.assertEqual((got, forget.called), (shown, forgotten), (disc, auto))

    def test_the_files_are_tried_again_only_for_a_cover_picked_automatically(self):
        self.sql("INSERT INTO albums (id, key, title, artist, folder, art_hash, art_src) VALUES (1, 'k', 'T', 'A', '.', 'pick', '')")
        picture = self.put("music/cover.jpg")
        outside = self.put("elsewhere/cover.jpg")
        for auto, source, tried, src in ((False, picture, False, ""), (True, None, False, ""), (True, picture, True, "cover.jpg"), (True, outside, True, "")):
            self.sql("UPDATE albums SET art_src = '', art_src_mtime = 0, art_hash = 'pick'")
            with (
                mock.patch.object(covers, "chosen_digests", return_value={"k": ("pick", auto)}),
                mock.patch.object(covers, "chosen", return_value={"digest": "pick"}),
                mock.patch.object(covers, "forget_auto"),
                mock.patch.object(scanner, "_art_source", return_value=source),
                mock.patch.object(scanner.art, "make_thumbnails", return_value="file") as make,
            ):
                self.assertEqual(scanner.refresh_art(libraries.roots(), progress=False), 0, "a pick that stays is no news")
            self.assertEqual((make.called, database.query("SELECT art_src FROM albums")[0]["art_src"]), (tried, src), (auto, source))
        with mock.patch.object(scanner, "_art_source", return_value=outside), mock.patch.object(scanner.art, "make_thumbnails", return_value="file"):
            self.assertEqual(scanner.refresh_album_art(1), "file")
        self.assertEqual(database.query("SELECT art_src FROM albums")[0]["art_src"], "", "a picture outside the music folders has no path in the library")

    # ── what is gone, and what is still coming ──

    def test_many_tracks_but_a_small_part_of_the_library_leave_at_once(self):
        gone = [str(n) for n in range(60)]
        for total, count, sure in ((1000, 60, 60), (1000, 50, 50), (100, 50, 50), (100, 60, 0)):
            with mock.patch.object(database, "counts", return_value={"tracks": total}):
                self.assertEqual(len(scanner._sure_gone(gone[:count], False)[0]), sure, (total, count))

    def test_only_what_was_gone_the_first_time_too_leaves(self):
        gone = [str(n) for n in range(60)]
        scanner._doubt = {"paths": set(gone[:40]), "at": 0}
        with mock.patch.object(database, "counts", return_value={"tracks": 60}):
            self.assertEqual(scanner._sure_gone(gone, False), (gone[:40], 20))

    def test_a_sheet_that_knows_no_more_is_noted_and_the_track_not_read(self):
        self.put("music/1.flac")
        scanner.scan()
        rows = [{"path": p, "folder": ".", "cue": ""} for p in ("1.flac", "new.flac")]
        with mock.patch.object(scanner, "_read_cue", return_value=(({}, {}), True)), mock.patch.object(scanner.tags, "cue_knows_more", return_value=False):
            self.assertEqual(scanner._other_cue(libraries.roots(), rows, {".": "sheet"}, {}), [])
        self.assertEqual(database.query("SELECT cue FROM tracks")[0]["cue"], "sheet")

    def test_only_files_are_listed_and_nothing_of_a_music_folder_that_is_away(self):
        (self.music / "A" / "dir.flac").mkdir(parents=True)
        self.put("music/A/1.flac")
        libs = libraries.roots()
        self.assertEqual(sorted(scanner._list_folders(libs, [], {"A"}, set())), ["A/1.flac"])
        self.assertEqual(scanner._list_folders(libs, libs, {"A"}, set()), {})

    def test_a_file_waited_for_is_forgotten_only_by_a_look_into_its_folder(self):
        for folders, left in (({"B"}, ["A/x"]), ({"A"}, []), (None, [])):
            scanner._seen.clear()
            scanner._seen["A/x"] = (1.0, 1)
            scanner._settle([], {}, [], folders)
            self.assertEqual(list(scanner._seen), left, folders)
        scanner._settle(["A/x"], {"A/x": (time.time(), 1)}, [], {"A"})
        self.assertEqual(list(scanner._seen), ["A/x"])

    def test_a_folder_with_a_file_still_waited_for_is_not_complete(self):
        scanner._arriving.update({"A": 0.0, "B": 0.0})
        scanner._seen["A/x.flac"] = (1.0, 1)
        self.assertEqual(scanner._finished(time.time()), ["B"])

    def test_a_track_of_no_album_yet_names_none(self):
        self.put("music/1.flac")
        scanner.scan()
        self.sql("UPDATE tracks SET album_id = NULL")
        self.sql("DELETE FROM albums")
        self.assertEqual(scanner.album_ids_in({"."}), set())

    def test_the_folders_of_a_music_folder_that_is_away_are_not_gone(self):
        self.put("music/A/1.flac")
        away = self.second_folder("nas", "B/1.flac")
        libs = libraries.roots()
        scanner._changed_folders(libs)
        shutil.rmtree(away.path)
        self.assertEqual(scanner._changed_folders(libs), set())

    def test_new_folders_are_looked_for_beside_an_arriving_one_in_its_own_music_folder(self):
        self.second_folder("nas", "New/1.flac")
        self.put("music/Next/1.flac")
        self.put("music/Next/@eaDir/x")
        self.put("music/Next/bad/x")
        libs = libraries.roots()

        def look(arriving):
            scanner._dirs.clear()
            with mock.patch.object(scanner, "arriving_folders", return_value={arriving}), mock.patch.object(libraries, "readable", lambda n: n != "bad"):
                return scanner._around_arrivals(libs) - {arriving}

        self.assertEqual(look("."), {"Next"})
        self.assertEqual(look("A"), {"Next"}, "beside a folder at the top")
        self.assertEqual(look("@nas"), {"@nas/New"}, "a music folder has nothing beside it")
        self.assertEqual(look("@nas/Old"), {"@nas/New"})

    def test_the_minutes_between_checks_are_one_of_those_offered(self):
        for saved, minutes in ((15, 15), (0, 0), (7, config.SCAN_CHECK_MIN), ("15", config.SCAN_CHECK_MIN), (None, config.SCAN_CHECK_MIN)):
            renderers.save_settings(scan_check_min=saved)
            self.assertEqual(scanner.check_minutes(), minutes, saved)

    def test_a_file_due_for_another_try_is_looked_at_if_its_folder_is_known(self):
        scanner._dirs["A"] = 1.0
        with (
            mock.patch.object(scanner, "_around_arrivals", return_value=set()),
            mock.patch.object(scanner, "_changed_folders", return_value=set()),
            mock.patch.object(scanner, "_tried_again", return_value={"A/1.flac", "Z/1.flac"}),
            mock.patch.object(scanner, "scan", return_value={}) as scan,
            mock.patch.object(scanner, "_arrivals_changed"),
        ):
            scanner.watch_step(libraries.roots(), True)
        self.assertEqual(scan.call_args.kwargs["folders"], {"A"})

    def test_a_folder_that_cannot_be_named_in_an_error_is_not_noted(self):
        def walk(root, onerror):
            onerror(OSError("no name"))
            onerror(PermissionError(13, "no", str(self.music / "A")))
            return iter(())

        with mock.patch.object(os, "walk", walk):
            unread = set()
            self.assertEqual(scanner.walk(self.music, unread=unread), {})
            self.assertEqual(unread, {"A"})
            self.assertEqual(scanner.walk(self.music), {})

    def test_a_folder_whose_date_cannot_be_read_is_listed_without_one(self):
        self.put("music/A/1.flac")
        self.put("music/bad/1.flac")
        stat = os.stat

        def failing(path, *a, **k):
            if str(path).endswith("A"):
                raise PermissionError
            return stat(path, *a, **k)

        dirs = {}
        self.put("music/A/bad.flac")
        with mock.patch.object(os, "stat", failing), mock.patch.object(libraries, "readable", lambda n: not n.startswith("bad")):
            found = scanner.walk(self.music, dirs)
        self.assertEqual((list(found), list(dirs)), (["A/1.flac"], ["."]))

    def test_a_damaged_file_that_changed_starts_its_tries_again(self):
        def tries(sig):
            scanner._is_damaged("a", sig)
            return scanner._tries["a"][0]

        self.assertEqual([tries((1, 1)), tries((1, 1)), tries((2, 2))], [0, 1, 0])
        scanner._tries.clear()
        self.assertEqual(tries((2, 2)), 0)

    def test_a_file_is_not_called_damaged_when_nothing_here_reads_tags(self):
        self.put("music/a.flac")
        with mock.patch.object(scanner.media, "reads_tags", return_value=False):
            self.assertFalse(scanner._opens("a.flac", libraries.roots()))

    def test_other_sound_is_another_length_or_format_not_other_tags(self):
        self.sql(
            "INSERT INTO tracks (path, folder, mtime, size, title, album, artist, duration, codec, sample_rate, bits, home_key)"
            " VALUES ('a', '.', 1, 1, 't', 'a', 'x', 10, 'flac', 44100, 16, 'key')"
        )
        was = {"duration": 10.01, "codec": "flac", "sample_rate": 44100, "bits": 16}
        self.assertEqual(scanner._other_sound("a", was), "")
        for change in ({"duration": 11}, {"duration": None}, {"codec": "mp3"}, {"sample_rate": 48000}, {"bits": 24}):
            self.assertEqual(scanner._other_sound("a", was | change), "key", change)
        self.sql("UPDATE tracks SET home_key = '', duration = 0")
        self.assertEqual(scanner._other_sound("a", was | {"duration": None, "bits": 24}), "", "of no album yet")


class ScanLoopTest(unittest.TestCase):
    """The scanner's thread, on a clock that the test moves."""

    class Stop(BaseException):
        pass

    def run_loop(self, scans, rounds, minutes=5, arriving=(), step=None, interval=60):
        """`rounds`: how long each wait lasted; the thread ends when there are none left."""
        now, waits, out, trigger = [1000.0], [], io.StringIO(), threading.Event()
        left = list(rounds)
        did = []

        def wait(timeout):
            waits.append(timeout)
            if not left:
                raise self.Stop
            passed = left.pop(0)
            if passed == "asked":
                trigger.set()
            else:
                now[0] += passed

        def scan(**kw):
            did.append("scan")
            answer = scans.pop(0)
            if isinstance(answer, Exception):
                raise answer
            return answer

        def watch(libs, check):
            did.append(("look", check))
            if isinstance(step, Exception):
                arrivals.clear()
                raise step
            arrivals.clear()
            return 1.0

        arrivals = set(arriving)
        trigger.wait = wait
        with mock.patch.object(threading, "Thread") as thread, mock.patch.object(scanner.time, "time", lambda: now[0]):
            scanner.start_background(interval)
            loop = thread.call_args.kwargs["target"]
            with (
                mock.patch.object(scanner, "_trigger", trigger),
                mock.patch.object(scanner, "scan", scan),
                mock.patch.object(scanner, "watch_step", watch),
                mock.patch.object(scanner, "check_minutes", lambda: minutes),
                mock.patch.object(scanner, "arriving_folders", lambda: set(arrivals)),
                mock.patch.object(scanner, "_arrivals_changed"),
                mock.patch.object(libraries, "roots", return_value=[]),
                contextlib.redirect_stdout(out),
                self.assertRaises(self.Stop),
            ):
                loop()
        return did, waits, out.getvalue()

    def test_a_scan_at_the_start_and_again_after_the_interval(self):
        did, waits, _ = self.run_loop([{}, {}], [3600], minutes=0, interval=600)
        self.assertEqual(did, ["scan"])
        self.assertEqual(waits, [30.0, 30.0])
        did, _, _ = self.run_loop([{}, {}], [3600], minutes=0, interval=60)
        self.assertEqual(did, ["scan", "scan"])

    def test_a_scan_that_fails_is_said_once_and_tried_again_soon(self):
        did, _, said = self.run_loop([OSError("not mounted"), OSError("not mounted")], [scanner.SCAN_RETRY], minutes=0)
        self.assertEqual(did, ["scan", "scan"])
        self.assertEqual(said.count("library scan failed"), 1)

    def test_an_unsure_scan_is_made_again_soon(self):
        did, _, _ = self.run_loop([{"unsure": 5}, {}], [scanner.SCAN_RETRY], minutes=0)
        self.assertEqual(did, ["scan", "scan"])

    def test_folders_are_looked_at_when_their_time_has_come(self):
        did, waits, _ = self.run_loop([{}], [30] * 11, minutes=5, interval=600)
        self.assertEqual(did, ["scan", ("look", True)])

    def test_arriving_music_is_looked_at_sooner_than_the_check(self):
        did, waits, _ = self.run_loop([{}], [scanner.RECHECK_SECONDS], minutes=0, arriving={"A"}, interval=600)
        self.assertEqual(did, ["scan", ("look", False)])

    def test_a_scan_asked_for_does_not_wait_for_its_time(self):
        did, _, _ = self.run_loop([{}, {}], ["asked"], minutes=0, interval=600)
        self.assertEqual(did, ["scan", "scan"])

    def test_a_look_that_fails_does_not_end_the_thread(self):
        did, _, said = self.run_loop([{}], [scanner.RECHECK_SECONDS], minutes=0, arriving={"A"}, step=OSError("gone"), interval=600)
        self.assertEqual(did, ["scan", ("look", False)])
        self.assertIn("new music check failed: gone", said)


if __name__ == "__main__":
    unittest.main()
