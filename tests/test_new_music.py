"""New music while it is being copied: each file read once its own copy is done, the album filling in, marked arriving
until its folder is quiet; the folder check that finds new and removed folders between scans."""

import contextlib
import os
import shutil
import subprocess
import tempfile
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


if __name__ == "__main__":
    unittest.main()
