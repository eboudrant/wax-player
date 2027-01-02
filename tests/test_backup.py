"""Backups of the owner's data: what a zip holds, keeping the last ones, every day, restoring (safely), the API."""

import contextlib
import http.server
import io
import json
import os
import shutil
import sqlite3
import subprocess
import sys
import tempfile
import threading
import time
import unittest
import urllib.error
import urllib.request
import zipfile
from pathlib import Path
from unittest import mock

from server import backup, config, database, gdrive, jam, renderers, signin
from server.handler import Handler


def stamp_of(at: float):
    real = time.strftime
    return lambda how, t=None: real(how, t or time.gmtime(at))


class BackupTest(unittest.TestCase):
    def setUp(self):
        from_ = mock.patch.object(backup, "data_from", "")
        from_.start()
        self.addCleanup(from_.stop)
        self.tmp = tempfile.TemporaryDirectory()
        root = Path(self.tmp.name)
        self.data = root / "data"
        self.data.mkdir()
        self.saved = (config.DATA_DIR, config.BACKUP_DIR, config.ART_DIR, renderers.SETTINGS_FILE)
        config.DATA_DIR, config.BACKUP_DIR, config.ART_DIR = self.data, self.data / "backups", self.data / "art"
        renderers.SETTINGS_FILE = self.data / "settings.json"
        config.ART_DIR.mkdir()
        self.c = database.connect(self.data / "library.db", self.data / "user.db")
        from server import covers

        self.c.executescript(covers.COVERS_SCHEMA)
        self.c.execute("INSERT INTO u.likes (kind, key, created) VALUES ('album', 'A\x1fa', 1)")
        self.c.execute("INSERT INTO u.album_covers (album_key, digest, source, url, chosen_at) VALUES ('A\x1fa', 'abc123', 'musicbrainz', 'u', 1)")
        self.c.commit()
        (config.ART_DIR / "abc123-300.jpg").write_bytes(b"jpeg")
        (config.ART_DIR / "fff000-300.jpg").write_bytes(b"files' own art: made again by a scan")
        (self.data / "queues").mkdir()
        (self.data / "queues" / "evo.json").write_text('{"index": 3}')
        renderers.save_settings(incognito=False, music_dirs=[])

    def tearDown(self):
        self.c.close()
        database._conn = None
        config.DATA_DIR, config.BACKUP_DIR, config.ART_DIR, renderers.SETTINGS_FILE = self.saved
        self.tmp.cleanup()

    def likes(self, path=None):
        c = sqlite3.connect(str(path or self.data / "user.db"))
        try:
            return c.execute("SELECT key FROM likes").fetchall()
        finally:
            c.close()

    def test_a_backup_holds_the_owners_data(self):
        p = backup.make_zip(config.BACKUP_DIR)
        self.assertTrue(backup.NAME.match(p.name))
        with zipfile.ZipFile(p) as z:
            names = set(z.namelist())
            z.extract("user.db", self.tmp.name)
            manifest = json.loads(z.read("manifest.json"))
        self.assertEqual(names, {"user.db", "settings.json", "queues/evo.json", "covers/abc123-300.jpg", "manifest.json"})
        self.assertEqual(self.likes(Path(self.tmp.name) / "user.db"), [("A\x1fa",)], "a consistent copy, written while open")
        self.assertEqual(manifest["app"], "wax-player")
        with zipfile.ZipFile(backup.make_zip(config.BACKUP_DIR, include_library=True)) as z:
            self.assertIn("library.db", z.namelist(), "the library cache when asked")
        self.assertEqual([p.name for p in config.BACKUP_DIR.glob(".*")], [], "no half-written file left")

    def test_a_backup_holds_a_picture_of_the_folder_that_was_chosen(self):
        self.c.execute("INSERT INTO u.album_covers (album_key, digest, source, url, chosen_at) VALUES ('B\x1fb', 'bac000', 'files', '', 1)")
        self.c.commit()
        (config.ART_DIR / "bac000-300.jpg").write_bytes(b"the back: a scan makes the front only")
        with zipfile.ZipFile(backup.make_zip(config.BACKUP_DIR)) as z:
            self.assertEqual([n for n in z.namelist() if n.startswith("covers/")], ["covers/abc123-300.jpg", "covers/bac000-300.jpg"])

    def test_the_last_ones_are_kept(self):
        for i in range(4):
            (config.BACKUP_DIR).mkdir(exist_ok=True)
            (config.BACKUP_DIR / f"wax-player-backup-2026010{i + 1}-030000.zip").write_bytes(b"x")
        (config.BACKUP_DIR / "my-notes.zip").write_bytes(b"not ours")
        self.assertEqual(backup.prune(config.BACKUP_DIR, 2), 2)
        left = sorted(p.name for p in config.BACKUP_DIR.iterdir())
        self.assertEqual(left, ["my-notes.zip", "wax-player-backup-20260103-030000.zip", "wax-player-backup-20260104-030000.zip"])

    def test_a_clock_that_ran_ahead_costs_no_backup(self):
        """Its names are the newest for years: each true one went at the next run."""
        day, start = 86400, 1798900000  # January 2027

        def name(at):
            return time.strftime(f"{backup.PREFIX}%Y%m%d-%H%M%S.zip", time.localtime(at))

        ahead = [name(start + 1500 * day + n * day) for n in range(30)]
        true = [name(start - n * day) for n in range(30, 0, -1)]

        def check(there, run):
            for n in range(1, 4):  # a new one each day
                with mock.patch.object(time, "time", return_value=start + n * day):
                    there.append(name(start + n * day))
                    run(30)
                    self.assertEqual(sorted(there), sorted(true[n:] + [name(start + d * day) for d in range(1, n + 1)] + ahead))
            with mock.patch.object(time, "time", return_value=5 * day):  # never set: 1970
                was = sorted(there)
                there.append(name(5 * day))
                run(30)
                run(5)
                self.assertEqual(sorted(there), sorted([*was, name(5 * day)]))
            with mock.patch.object(time, "time", return_value=start + 2000 * day):  # their day has come
                run(30)
                self.assertEqual(sorted(there), ahead)

        drive = true + ahead
        files = mock.patch.object(backup.gdrive, "list_backups", lambda: [{"name": n, "id": n} for n in drive])
        with files, mock.patch.object(backup.gdrive, "delete", drive.remove):
            check(drive, backup.prune_drive)

        folder = Path(self.tmp.name) / "many"
        folder.mkdir()

        class Folder(list):
            """The names in the folder, as a list."""

            def append(self, n):
                (folder / n).write_bytes(b"x")

            def __iter__(self):
                return iter(p.name for p in folder.iterdir())

        for n in true + ahead:
            (folder / n).write_bytes(b"x")
        check(Folder(), lambda keep: backup.prune(folder, keep))

    def test_of_those_ahead_as_many_stay(self):
        names = [f"{backup.PREFIX}209{n}0101-000000.zip" for n in range(5)]
        self.assertEqual([names[i] for i in backup._old(names, 2)], names[2:])
        self.assertEqual(backup._old(names, 0), [])

    def test_a_backup_is_on_the_disk_before_it_has_its_name_and_before_one_is_removed(self):
        steps = []
        real, replace = backup._on_disk, Path.replace
        with (
            mock.patch.object(backup, "_on_disk", lambda p, files=False: (steps.append(f"kept {p.suffix}"), real(p, files))),
            mock.patch.object(Path, "replace", lambda p, to: (steps.append(f"named {to.suffix}") if to.suffix == ".zip" else None, replace(p, to))[1]),
            mock.patch.object(backup, "prune", lambda *a, **k: steps.append("prune")),
        ):
            backup.run()
            self.assertEqual(steps, ["kept .part", "named .zip", "kept ", "prune"])
            steps.clear()
            with mock.patch.object(backup, "_on_disk", side_effect=OSError("the disk is full")), self.assertRaises(backup.BackupError):
                backup.run()
        self.assertEqual(steps, [], "one that could not be kept has no name, and no other one goes for it")
        self.assertEqual(len(list(config.BACKUP_DIR.glob(".*.part"))), 0)

    def test_run_and_settings(self):
        backup.save_settings(keep=5, time="04:15")
        r = backup.run()
        self.assertEqual(len(r["done"]), 1)
        self.assertEqual((backup.status()["last_name"], backup.settings()["time"]), (r["done"][0]["name"], "04:15"))
        self.assertEqual(len(backup.list_local()), 1)
        for bad in ({"keep": 7}, {"time": "25:00"}, {"dir": "relative/path"}):
            with self.assertRaises(ValueError):
                backup.save_settings(**bad)
        other = Path(self.tmp.name) / "nas-share" / "wax-player"
        backup.save_settings(dir=str(other))
        self.assertTrue(other.is_dir(), "a folder chosen in Settings is made")
        backup.run()
        self.assertEqual(len(list(other.glob("wax-player-backup-*.zip"))), 1)
        backup.save_settings(local_on=False)
        self.assertEqual(backup.run()["done"], [], "off: nothing written")

    def test_the_ones_from_before_another_folder_was_chosen(self):
        """They were still there, and neither in the list nor to be restored."""
        own = backup.make_zip(config.BACKUP_DIR)
        (config.BACKUP_DIR / "holiday.zip").write_bytes(b"not one of ours")
        chosen = Path(self.tmp.name) / "chosen"
        backup.save_settings(dir=str(chosen))
        with mock.patch.object(time, "strftime", stamp_of(time.time() + 60)):
            new = backup.make_zip(chosen)
        self.assertEqual([b["name"] for b in backup.list_local()], [new.name, own.name])
        self.assertEqual([backup.local_file(n) for n in (new.name, own.name)], [new, own])
        (chosen / own.name).write_bytes(own.read_bytes())  # copied there by hand: once in the list
        self.assertEqual([b["name"] for b in backup.list_local()], [new.name, own.name])
        self.assertEqual(backup.local_file(own.name), chosen / own.name)
        for name in ("holiday.zip", "../backups/" + own.name, "", None):
            with self.assertRaises(backup.BackupError):
                backup.local_file(name)
        real = Path.is_dir
        with mock.patch.object(Path, "is_dir", lambda p: mock.Mock(side_effect=OSError("away"))() if p == chosen else real(p)):
            self.assertEqual([b["name"] for b in backup.list_local()], [own.name], "the chosen folder cannot be asked")
        backup.prune(chosen, 1)
        self.assertTrue(own.is_file(), "only those of the chosen folder are cleared away")

    def test_every_day_once_at_its_time(self):
        t = time.mktime((2026, 12, 12, 10, 0, 0, 0, 0, -1))
        self.assertFalse(backup._due(t, "11:00", None), "not yet")
        self.assertTrue(backup._due(t, "03:30", None))
        self.assertFalse(backup._due(t, "03:30", t - 3600), "tried today after its time")
        self.assertTrue(backup._due(t, "03:30", t - 86400), "tried yesterday")

    def test_restore_backs_up_first_and_applies_at_the_next_start(self):
        saved = backup.make_zip(config.BACKUP_DIR)
        self.c.execute("DELETE FROM u.likes")
        self.c.commit()
        (self.data / "queues" / "evo.json").write_text('{"index": 9}')
        (config.ART_DIR / "abc123-300.jpg").unlink()
        r = backup.restore(saved, exit_after=None)
        self.assertTrue(r["safety"].startswith(backup.SAFETY_PREFIX), "the current data saved first")
        self.assertTrue((self.data / backup.PENDING / "user.db").is_file())
        self.c.close()
        database._conn = None
        self.assertTrue(backup.apply_pending(), "the next start")
        self.assertEqual(self.likes(), [("A\x1fa",)])
        self.assertEqual(json.loads((self.data / "queues" / "evo.json").read_text()), {"index": 3})
        self.assertTrue((config.ART_DIR / "abc123-300.jpg").is_file(), "a chosen cover back")
        self.assertFalse((self.data / backup.PENDING).exists())
        self.assertFalse(backup.apply_pending(), "once")
        self.c = database.connect(self.data / "library.db", self.data / "user.db")
        self.assertEqual(len(self.c.execute("SELECT * FROM u.likes").fetchall()), 1)

    def test_a_table_of_a_newer_server_is_kept_and_comes_back(self):
        """What only the server in Kotlin writes (u.radio_stations): this one starts with it, and has it in its backups."""
        said = "SELECT id, address, name FROM u.radio_stations"
        self.c.execute("CREATE TABLE u.radio_stations (id INTEGER PRIMARY KEY AUTOINCREMENT, address TEXT NOT NULL UNIQUE, name TEXT NOT NULL)")
        self.c.execute("INSERT INTO u.radio_stations (address, name) VALUES ('https://radio.example/live.aac', 'Radio Example')")
        self.c.commit()
        self.c.close()
        self.c = database.connect(self.data / "library.db", self.data / "user.db")
        before = [tuple(r) for r in self.c.execute(said)]
        self.assertEqual(before, [(1, "https://radio.example/live.aac", "Radio Example")])
        saved = backup.make_zip(config.BACKUP_DIR)
        self.c.execute("DELETE FROM u.radio_stations")
        self.c.commit()
        backup.restore(saved, exit_after=None)
        self.c.close()
        database._conn = None
        self.assertTrue(backup.apply_pending())
        self.c = database.connect(self.data / "library.db", self.data / "user.db")
        self.assertEqual([tuple(r) for r in self.c.execute(said)], before)

    def test_a_backup_from_before_the_jam_leaves_its_switch_off(self):
        saved = backup.make_zip(config.BACKUP_DIR)
        with zipfile.ZipFile(saved) as z:
            self.assertNotIn("jam", json.loads(z.read("settings.json")))
        for before in (False, True):
            with self.subTest(on_before_the_restore=before), mock.patch.object(signin, "is_on", lambda *a: True):
                renderers.save_settings(jam=before)
                self.assertEqual(jam.ready(), before)
                backup.restore(saved, exit_after=None)
                self.c.close()
                database._conn = None
                self.assertTrue(backup.apply_pending())
                self.assertFalse(jam.ready())
                self.assertEqual(jam.public()["on"], False)
                self.c = database.connect(self.data / "library.db", self.data / "user.db")

    def test_the_restored_env_file_counts_at_once(self):
        """The real server.py twice: with a restore that brings another data/.env, then without."""
        root = Path(__file__).resolve().parents[1]
        data = Path(self.tmp.name) / "whole"
        (data / backup.PENDING).mkdir(parents=True)
        (data / ".env").write_text("MUSIC_DIR_DISPLAY=/old/music\nOUTSIDE=1\n")
        (data / backup.PENDING / ".env").write_text("MUSIC_DIR_DISPLAY=/new/music\nHTTP_PORT=1\n")
        (data / backup.PENDING / "manifest.json").write_text("{}")
        say = "import os, runpy, sys; from server import database, config\n"
        say += "database.connect = lambda *a: (print('SAID', config.MUSIC_DIR_DISPLAY, os.environ.get('OUTSIDE'), config.HTTP_PORT), sys.exit(0))\n"
        say += "sys.argv = ['server.py']; runpy.run_path('server.py', run_name='__main__')"
        env = {k: v for k, v in os.environ.items() if k not in ("MUSIC_DIR_DISPLAY", "OUTSIDE")}
        env |= {"DATA_DIR": str(data), "HTTP_PORT": "8799", "FFMPEG": sys.executable, "FFPROBE": sys.executable}
        out = subprocess.run([sys.executable, "-c", say], cwd=root, env=env, capture_output=True, text=True, timeout=30)
        said = [line for line in out.stdout.splitlines() if line.startswith("SAID")]
        self.assertEqual(said, ["SAID /new/music None 8799"], out.stdout + out.stderr)  # the real environment still wins over the file
        self.assertEqual(out.stdout.count("Wax Player starts again"), 1, "once")

    def _asked_for_a_restore(self):
        """A backup with the queue at 3, then other data (the queue at 9, no like, no cover, another setting), and the restore asked for."""
        saved = backup.make_zip(config.BACKUP_DIR)
        self.c.execute("DELETE FROM u.likes")
        self.c.commit()
        (self.data / "queues" / "evo.json").write_text('{"index": 9}')
        (config.ART_DIR / "abc123-300.jpg").unlink()
        renderers.save_settings(incognito=True)
        backup.restore(saved, exit_after=None)
        self.c.close()
        database._conn = None

    def test_the_server_keeps_its_name(self):
        """A backup has the server's name (then it is that server again), or is older than the name (then the present one stays)."""
        for older in (False, True):
            saved = backup.make_zip(config.BACKUP_DIR)
            was = database.server_id()
            if older:
                with zipfile.ZipFile(saved) as z:
                    files = {n: z.read(n) for n in z.namelist()}
                old = self.data / "old.db"
                old.write_bytes(files["user.db"])
                c = sqlite3.connect(str(old))
                c.execute("DROP TABLE this_server")
                c.commit()
                c.close()
                files["user.db"] = old.read_bytes()
                with zipfile.ZipFile(saved, "w") as z:
                    for name, data in files.items():
                        z.writestr(name, data)
            self.c.execute("UPDATE u.this_server SET id = 'now'")
            self.c.commit()
            backup.restore(saved, exit_after=None)
            self.c.close()
            database._conn = None
            self.assertTrue(backup.apply_pending())
            self.c = database.connect(self.data / "library.db", self.data / "user.db")
            self.assertEqual(database.server_id(), "now" if older else was)

    def test_a_restore_cut_anywhere_is_finished_by_the_next_start(self):
        class PowerCut(BaseException):
            pass

        moves, real, cut_at = [], Path.replace, None

        def replace(path, target):
            if backup.PENDING in path.parts:
                moves.append(path.name)
                if len(moves) == cut_at:
                    raise PowerCut
            return real(path, target)

        for cut_at in range(1, 10):
            moves.clear()
            self._asked_for_a_restore()
            with mock.patch.object(Path, "replace", replace):
                try:
                    backup.apply_pending()
                    cut = False
                except PowerCut:
                    cut = True
                    self.assertTrue(backup.apply_pending(), f"the start after a cut at move {cut_at}")
            with self.subTest(cut_at=cut_at, cut=cut):
                self.assertEqual(self.likes(), [("A\x1fa",)])
                self.assertEqual(json.loads((self.data / "queues" / "evo.json").read_text()), {"index": 3})
                self.assertTrue((config.ART_DIR / "abc123-300.jpg").is_file())
                self.assertFalse(renderers.load_settings()["incognito"])
                self.assertFalse((self.data / backup.PENDING).exists())
                self.assertFalse(backup.apply_pending(), "once")
            self.c = database.connect(self.data / "library.db", self.data / "user.db")
            if not cut:
                break
        self.assertFalse(cut, "every move was cut once")
        self.assertEqual(cut_at, 5, "user.db, settings.json, queues, one cover, then none left")

    def test_a_restore_that_cannot_be_written(self):
        for stuck, restored in (("user.db", False), ("queues", True)):
            real = Path.replace

            def replace(path, target, stuck=stuck, real=real):
                if backup.PENDING in path.parts and path.name == stuck:
                    raise PermissionError("read only")
                return real(path, target)

            self._asked_for_a_restore()
            with mock.patch.object(Path, "replace", replace):
                self.assertEqual(backup.apply_pending(), restored, stuck)
            self.assertIn("restore", backup.status()["error"], "Settings says so")
            self.assertEqual(bool(self.likes()), restored)
            self.assertEqual(backup.apply_pending(), restored, "given up as a whole, or finished at the next start: never half")
            self.assertEqual(json.loads((self.data / "queues" / "evo.json").read_text()), {"index": 3 if restored else 9})
            self.c = database.connect(self.data / "library.db", self.data / "user.db")
            self.c.execute("INSERT OR IGNORE INTO u.likes (kind, key, created) VALUES ('album', 'A\x1fa', 1)")
            self.c.commit()
            (self.data / "queues" / "evo.json").write_text('{"index": 3}')
            (config.ART_DIR / "abc123-300.jpg").write_bytes(b"jpeg")

    def test_a_restore_that_fails_keeps_the_last_changes(self):
        """They are in the journal beside the database when the server starts again without closing it: they were gone."""
        saved = backup.make_zip(config.BACKUP_DIR)
        self.c.execute("PRAGMA u.wal_checkpoint(TRUNCATE)")
        self.c.execute("INSERT INTO u.likes (kind, key, created) VALUES ('album', 'late', 2)")
        self.c.commit()
        user, journal = self.data / "user.db", self.data / "user.db-wal"
        as_left = {p: p.read_bytes() for p in (user, journal)}  # before the connection closes and folds the journal in
        backup.restore(saved, exit_after=None)
        self.c.close()
        database._conn = None
        real = Path.replace

        def start(stop):
            """One start, where moving the restored database ends with `stop`."""

            def replace(path, target):
                if stop and backup.PENDING in path.parts and path.name == "user.db":
                    raise stop
                return real(path, target)

            with mock.patch.object(Path, "replace", replace):
                return backup.apply_pending()

        for p, was in as_left.items():
            p.write_bytes(was)
        with self.assertRaises(KeyboardInterrupt):  # the power goes
            start(KeyboardInterrupt())
        self.assertFalse(start(PermissionError("read only")), "and the next start cannot write")
        self.assertIn("your data is as it was", backup.status()["error"])
        self.assertEqual(sorted(self.likes()), [("A\x1fa",), ("late",)])
        self.assertEqual(list(self.data.glob("*.old")), [])

        for p, was in as_left.items():
            p.write_bytes(was)
        backup.restore(saved, exit_after=None)
        for p, was in as_left.items():
            p.write_bytes(was)
        self.assertTrue(start(None))
        self.assertEqual(self.likes(), [("A\x1fa",)], "restored: the old journal is not read into it")
        self.assertEqual(list(self.data.glob("*.old")), [])

    def test_a_journal_set_aside_long_ago_never_comes_back(self):
        """The power went between the restored database and the clearing away: a later restore that failed put it beside the new one."""
        old = self.data / "user.db-wal.old"
        saved = backup.make_zip(config.BACKUP_DIR)
        backup.restore(saved, exit_after=None)
        self.c.close()
        database._conn = None
        (self.data / "user.db-wal").write_bytes(b"of the old one")
        with mock.patch.object(backup, "_on_disk", side_effect=KeyboardInterrupt), self.assertRaises(KeyboardInterrupt):
            backup.apply_pending()
        self.assertTrue(old.exists())
        self.assertTrue(backup.apply_pending(), "the next start goes on")
        self.assertFalse(old.exists())
        old.write_bytes(b"left by whatever else")
        self.c = database.connect(self.data / "library.db", self.data / "user.db")
        backup.restore(saved, exit_after=None)
        self.assertFalse(old.exists(), "no restore waited: it is of an old one")

    def test_what_was_unpacked_is_on_the_disk_before_it_counts(self):
        """A power cut soon after could leave its files empty, and the next start put them in place."""
        saved = backup.make_zip(config.BACKUP_DIR)
        real, seen = os.fsync, set()

        def fsync(fd):
            seen.add(os.fstat(fd).st_ino)
            real(fd)

        with mock.patch.object(os, "fsync", fsync):
            backup.restore(saved, exit_after=None)
        files = [p for p in (self.data / backup.PENDING).rglob("*") if p.is_file()]
        self.assertGreater(len(files), 3)
        self.assertEqual([p.name for p in files if p.stat().st_ino not in seen], [])

    def test_a_backup_half_unpacked_is_never_applied(self):
        saved = backup.make_zip(config.BACKUP_DIR)
        with mock.patch.object(backup, "_check", side_effect=backup.BackupError("damaged")) as check, self.assertRaises(backup.BackupError):
            backup.restore(saved, exit_after=None)
        into = check.call_args.args[1]
        self.assertEqual(into, self.data / backup.UNPACKING)
        self.assertFalse(into.exists())
        into.mkdir()  # the power went while it was unpacked
        (into / "manifest.json").write_text('{"app": "wax-player"}')
        self.assertFalse(backup.apply_pending())
        self.assertTrue(backup.restore(saved, exit_after=None)["restored"], "what was left there is in nobody's way")
        self.assertFalse(into.exists())

    def test_a_backup_of_a_newer_version_is_refused(self):
        with mock.patch.object(config, "VERSION", "26.12.0"), mock.patch.object(backup, "READS_FROM", "26.12.0"):
            saved = backup.make_zip(config.BACKUP_DIR)
        with mock.patch.object(config, "VERSION", "26.11.0"), self.assertRaisesRegex(backup.BackupError, r"app-2026\.12.*update first"):
            backup.restore(saved, exit_after=None)
        self.assertFalse((self.data / backup.PENDING).exists())
        for version in ("26.12.0", "26.12.1", "dev"):
            with mock.patch.object(config, "VERSION", version):
                self.assertTrue(backup.restore(saved, exit_after=None)["restored"], version)

    def with_manifest(self, saved, **more):
        """The same backup, its manifest saying something else."""
        other = saved.with_name("wax-player-backup-20300101-030000.zip")
        with zipfile.ZipFile(saved) as a, zipfile.ZipFile(other, "w") as b:
            for n in a.namelist():
                data = a.read(n)
                if n == "manifest.json":
                    data = json.dumps({k: v for k, v in {**json.loads(data), **more}.items() if v is not None}).encode()
                b.writestr(n, data)
        return other

    def test_a_backup_of_a_newer_version_that_says_it_can_be_read_here(self):
        with mock.patch.object(config, "VERSION", "26.12.0"), mock.patch.object(backup, "READS_FROM", "26.10.0"):
            saved = backup.make_zip(config.BACKUP_DIR)
        with mock.patch.object(config, "VERSION", "26.11.0"):
            self.assertTrue(backup.restore(saved, exit_after=None)["restored"])
        for version, oldest in (
            ("26.9.0", "26.10.0"),
            ("26.11.0", "26.11.1"),
            ("26.11.0", "26.13.0"),
            ("26.11.0", None),
            ("26.11.0", ""),
            ("26.11.0", "26"),
            ("26.11.0", "v26.10.0"),
            ("26.11.0", "26.10.0 "),
            ("26.11.0", 26),
            ("26.11.0", ["26.10.0"]),
            ("26.11.0", True),
        ):
            other = self.with_manifest(saved, reads_from=oldest)
            with self.subTest(version=version, oldest=oldest), mock.patch.object(config, "VERSION", version):
                with self.assertRaisesRegex(backup.BackupError, "update first"):
                    backup.restore(other, exit_after=None)

    def says(self, zip_path):
        with zipfile.ZipFile(zip_path) as z:
            return json.loads(z.read("manifest.json")).get("reads_from")

    def test_what_it_says_counts_also_when_its_own_version_is_no_number(self):
        saved = backup.make_zip(config.BACKUP_DIR)
        with mock.patch.object(config, "VERSION", "26.11.0"):
            for version in ("dev", "", "28.0", "28.0.0-rc1", "28.0.0 "):
                with self.subTest(version=version):
                    with self.assertRaisesRegex(backup.BackupError, "update first"):
                        backup.restore(self.with_manifest(saved, version=version, reads_from="28.0.0"), exit_after=None)
                    self.assertTrue(backup.restore(self.with_manifest(saved, version=version, reads_from="26.10.0"), exit_after=None)["restored"])

    def test_data_that_a_newer_version_has_written_in(self):
        """28 keeps its data in another way, and its owner goes back: who else understands it, the older one cannot say."""

        def start(version):
            with mock.patch.object(config, "VERSION", version):
                backup.before_new_version()
                return self.says(backup.make_zip(config.BACKUP_DIR))

        self.assertEqual(start("27.8.0"), backup.READS_FROM)
        self.assertEqual(start("28.0.0"), backup.READS_FROM)
        self.assertEqual([start("27.8.0"), start("27.8.0"), start("27.9.0")], [None] * 3, "also at the starts after the first")
        self.assertTrue(all(self.says(z) is None for z in self._zips()[-1:]), "and the one made when it came back")
        self.assertEqual(start("28.0.1"), backup.READS_FROM)
        with mock.patch.object(config, "VERSION", "27.5.0"):  # one that knows nothing of this was in between
            (config.DATA_DIR / backup.LAST_VERSION).write_text("27.5.0")
        self.assertEqual([start("27.8.0"), start("27.8.0")], [None, None])

    def test_back_from_a_newer_version_with_settings_that_cannot_be_saved(self):
        (config.DATA_DIR / backup.LAST_VERSION).write_text("28.0.0")
        with mock.patch.object(config, "VERSION", "27.8.0"), mock.patch.object(renderers, "save_settings", side_effect=OSError("damaged")):
            made = backup.before_new_version()
        self.assertIsNotNone(made, "the data is saved all the same")
        self.assertIsNone(self.says(made))

    def test_data_that_came_with_a_newer_versions_backup(self):
        with mock.patch.object(config, "VERSION", "28.0.0"), mock.patch.object(backup, "READS_FROM", "27.8.0"):
            saved = backup.make_zip(config.BACKUP_DIR)
        with mock.patch.object(config, "VERSION", "27.9.0"):
            backup.restore(saved, exit_after=None)
            self.assertEqual(self.says(backup.make_zip(config.BACKUP_DIR)), backup.READS_FROM, "not before it is in place")
            self.assertTrue(backup.apply_pending())
            self.assertIsNone(self.says(backup.make_zip(config.BACKUP_DIR)))

    def test_a_newer_versions_backup_without_settings_leaves_those_that_are_here(self):
        renderers.save_settings(renderer_udn="uuid:mine")
        with mock.patch.object(config, "VERSION", "28.0.0"), mock.patch.object(backup, "READS_FROM", "27.8.0"):
            saved = backup.make_zip(config.BACKUP_DIR)
        for settings, wanted in ((None, "uuid:mine"), (b"{damaged", None)):
            other = saved.with_name("wax-player-backup-20300102-030000.zip")
            with zipfile.ZipFile(saved) as a, zipfile.ZipFile(other, "w") as b:
                for n in a.namelist():
                    if n != "settings.json":
                        b.writestr(n, a.read(n))
                if settings:
                    b.writestr("settings.json", settings)
            with self.subTest(settings=settings), mock.patch.object(config, "VERSION", "27.9.0"):
                backup.restore(other, exit_after=None)
                text = (config.DATA_DIR / backup.PENDING / "settings.json").read_bytes()
                if wanted:
                    self.assertEqual([json.loads(text).get(k) for k in ("renderer_udn", "data_newest")], [wanted, "28.0.0"])
                else:
                    self.assertEqual(text, settings, "as it came")

    def test_the_library_of_a_newer_version_is_left_out(self):
        with mock.patch.object(config, "VERSION", "26.12.0"), mock.patch.object(backup, "READS_FROM", "26.10.0"):
            saved = backup.make_zip(config.BACKUP_DIR, include_library=True)
        for version, comes in (("26.11.0", False), ("26.12.0", True), ("26.13.0", True)):
            with self.subTest(version=version), mock.patch.object(config, "VERSION", version):
                backup.restore(saved, exit_after=None)
                waits = config.DATA_DIR / backup.PENDING
                self.assertEqual(((waits / "user.db").is_file(), (waits / "library.db").is_file()), (True, comes))
        with mock.patch.object(config, "VERSION", "26.11.0"):
            backup.restore(saved, exit_after=None)
            library = config.DATA_DIR / "library.db"
            with contextlib.closing(sqlite3.connect(library)) as c:
                c.execute("CREATE TABLE IF NOT EXISTS it_is_ours (x)")
                c.commit()
            self.assertTrue(backup.apply_pending())
            with contextlib.closing(sqlite3.connect(library)) as c:
                self.assertTrue(c.execute("SELECT 1 FROM sqlite_master WHERE name = 'it_is_ours'").fetchone(), "the one that was here")

    def test_what_its_manifest_says_does_not_hide_data_of_another_kind(self):
        self.c.execute(f"PRAGMA u.user_version = {backup.profiles.VERSION + 1}")
        self.c.commit()
        with mock.patch.object(config, "VERSION", "26.12.0"), mock.patch.object(backup, "READS_FROM", "26.10.0"):
            saved = backup.make_zip(config.BACKUP_DIR)
        with mock.patch.object(config, "VERSION", "26.11.0"), self.assertRaisesRegex(backup.BackupError, "does not know"):
            backup.restore(saved, exit_after=None)

    def test_the_shape_of_the_data_and_who_understands_it(self):
        """Another table, another column: does a version as old as READS_FROM still understand this data, and lose nothing of it when it writes? Then
        the shape here follows (python3 -m unittest prints it). If not, READS_FROM is raised to the version that is being made, in the same commit."""
        with tempfile.TemporaryDirectory() as tmp:
            code = (
                "import json; from server import database; c = database.connect(); "
                "t = [r[0] for r in c.execute(\"SELECT name FROM u.sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%' ORDER BY name\")]; "
                "print(json.dumps({n: [r[1] for r in c.execute(f'PRAGMA u.table_info({n})')] for n in t}))"
            )
            env = {**os.environ, "DATA_DIR": tmp, "PYTHONPATH": str(Path(config.__file__).parent.parent)}
            out = subprocess.run([sys.executable, "-c", code], env=env, capture_output=True, text=True, check=True).stdout
        known = json.loads((Path(__file__).parent / "data-shape.json").read_text())
        self.assertEqual((known["reads_from"], known["user_version"]), (backup.READS_FROM, backup.profiles.VERSION))
        self.assertEqual(known["tables"], json.loads(out), out)

    def _zips(self):
        return sorted(config.BACKUP_DIR.glob(f"{backup.UPDATE_PREFIX}*.zip"))

    def test_the_oldest_safety_copy_can_be_restored(self):
        """It is about to go, as the restore makes one more: not before it is read, and not then either."""
        made = backup.make_zip(config.BACKUP_DIR, backup.SAFETY_PREFIX)
        names = [f"{backup.SAFETY_PREFIX}2026010{i}-030000.zip" for i in range(1, 6)]
        for n in names:
            (config.BACKUP_DIR / n).write_bytes(made.read_bytes())
        made.unlink()
        r = backup.restore(backup.local_file(names[0]), exit_after=None)
        self.assertEqual(r["restored"], names[0])
        self.assertTrue((self.data / backup.PENDING / "user.db").is_file())
        there = {p.name for p in config.BACKUP_DIR.glob(f"{backup.SAFETY_PREFIX}*.zip")}
        self.assertEqual(there, {*names, r["safety"]}, "one more for now")
        backup.restore(backup.local_file(names[4]), exit_after=None)
        self.assertEqual(len(list(config.BACKUP_DIR.glob(f"{backup.SAFETY_PREFIX}*.zip"))), 5)

    def test_a_restore_that_fails_leaves_no_more_copies_than_others(self):
        (bad := config.BACKUP_DIR / "wax-player-20260101-030000.zip").parent.mkdir(exist_ok=True)
        bad.write_bytes(b"no zip")
        made = backup.make_zip(config.BACKUP_DIR, backup.SAFETY_PREFIX)
        for i in range(1, 7):
            (config.BACKUP_DIR / f"{backup.SAFETY_PREFIX}2026010{i}-030000.zip").write_bytes(made.read_bytes())
        with self.assertRaises(backup.BackupError):
            backup.restore(bad, exit_after=None)
        self.assertEqual(len(list(config.BACKUP_DIR.glob(f"{backup.SAFETY_PREFIX}*.zip"))), 5)

    def test_files_and_a_clock_from_before_1980(self):
        """A zip knows no earlier date."""
        for p in (renderers.SETTINGS_FILE, self.data / "queues" / "evo.json", config.ART_DIR / "abc123-300.jpg"):
            os.utime(p, (0, 0))
        backup.run()
        self.assertEqual(backup.status()["error"], "")
        with mock.patch.object(backup.time, "time", return_value=86400.0), mock.patch.object(zipfile.time, "time", return_value=86400.0):
            p = backup.make_zip(config.BACKUP_DIR, "wax-player-early-")
        with zipfile.ZipFile(p) as z:
            self.assertEqual(json.loads(z.read("manifest.json"))["app"], "wax-player")
            self.assertIsNone(z.testzip())

    def test_a_clock_that_is_behind_or_far_ahead(self):
        """By its name the new one is the oldest then: it stays all the same."""
        backup.save_settings(keep=backup.KEEP_CHOICES[0])
        made = backup.make_zip(config.BACKUP_DIR, "wax-player-early-")
        for prefix, n in ((backup.PREFIX, backup.KEEP_CHOICES[0]), (backup.SAFETY_PREFIX, 5), (backup.UPDATE_PREFIX, 5)):
            for i in range(n):
                (config.BACKUP_DIR / f"{prefix}202912{i + 1:02}-030000.zip").write_bytes(made.read_bytes())
        for n, at in enumerate((86400.0, time.time(), 5e9)):
            with mock.patch.object(backup.time, "localtime", lambda s=at, *a: time.gmtime(s)), mock.patch.object(backup.time, "strftime", stamp_of(at)):
                new = config.BACKUP_DIR / backup.run()["done"][0]["name"]
                self.assertTrue(new.is_file())
                r = backup.restore(new, exit_after=None)
                self.assertTrue((config.BACKUP_DIR / r["safety"]).is_file())
                with mock.patch.object(config, "VERSION", f"26.9.{n}"):
                    self.assertTrue(backup.before_new_version().is_file())

    def test_whatever_fails_is_said_and_does_not_stop_the_start(self):
        with mock.patch.object(backup, "_write_zip", side_effect=ValueError("odd")):
            with self.assertRaises(backup.BackupError):
                backup.run()
            self.assertIn("odd", backup.status()["error"])
            with mock.patch.object(config, "VERSION", "26.9.0"):
                self.assertIsNone(backup.before_new_version())

    def test_a_chosen_folder_that_went_is_not_made_again(self):
        """The share it was on is not there: a backup beside it, on this disk, would only look like one."""
        share = Path(self.tmp.name) / "share" / "backups"
        backup.save_settings(dir=str(share))
        backup.run()
        self.assertEqual(len(list(share.glob("*.zip"))), 1)
        share.parent.rename(Path(self.tmp.name) / "away")
        with self.assertRaises(backup.BackupError):
            backup.run()
        self.assertIn("is not there", backup.status()["error"])
        kept = Path(self.tmp.name) / "away" / "backups"
        with self.assertRaisesRegex(backup.BackupError, "nothing was restored"):
            backup.restore(next(kept.glob("*.zip")), exit_after=None)
        self.assertFalse((self.data / backup.PENDING).exists())
        with mock.patch.object(config, "VERSION", "26.9.0"):  # it may change the data now: a copy where there is room for one, and where is said
            made = backup.before_new_version()
        self.assertEqual(made.parent, config.BACKUP_DIR)
        self.assertRegex(backup.status()["error"], f"is not there.* is in {config.BACKUP_DIR}")
        self.assertFalse(share.parent.exists())
        backup.save_settings(dir=str(share))  # chosen again: made
        backup.run()
        self.assertEqual(backup.status()["error"], "")

    def test_a_new_version_backs_the_data_up_before_opening_it(self):
        self.c.close()  # as at a start: nothing has opened the data yet
        database._conn = None
        with mock.patch.object(database, "connect", side_effect=AssertionError("the data was opened")):
            with mock.patch.object(config, "VERSION", "dev"):
                self.assertIsNone(backup.before_new_version(), "not from a checkout")
            with mock.patch.object(config, "VERSION", "1.0.0"):
                first = backup.before_new_version()
                self.assertIsNotNone(first, "which version it was is not known: backed up")
                self.assertIsNone(backup.before_new_version(), "the same version again")
            with mock.patch.object(config, "VERSION", "1.1.0"):
                self.assertIsNotNone(backup.before_new_version(), "an update")
            with mock.patch.object(config, "VERSION", "1.0.0"):
                self.assertIsNotNone(backup.before_new_version(), "going back is another version too")
        self.assertEqual(len(self._zips()), 3)
        with zipfile.ZipFile(first) as z:
            self.assertEqual(set(z.namelist()), {"user.db", "settings.json", "queues/evo.json", "covers/abc123-300.jpg", "manifest.json"})
        self.assertTrue(all(b["safety"] for b in backup.list_local()))
        pending = self.data / "check"
        pending.mkdir()
        backup._check(first, pending)  # a backup like the others: it can be restored
        self.assertEqual(self.likes(pending / "user.db"), [("A\x1fa",)])

    def test_a_new_install_has_nothing_to_back_up(self):
        self.c.close()
        database._conn = None
        (self.data / "user.db").unlink()
        with mock.patch.object(config, "VERSION", "1.0.0"):
            self.assertIsNone(backup.before_new_version())
        self.assertEqual((self.data / backup.LAST_VERSION).read_text(), "1.0.0\n")

    def test_a_full_disk_does_not_stop_the_server(self):
        full = OSError(28, "No space left on device")
        with mock.patch.object(config, "VERSION", "1.1.0"), mock.patch.object(backup, "_write_zip", side_effect=full):
            with mock.patch.object(renderers, "save_settings", side_effect=full):
                self.assertIsNone(backup.before_new_version())  # no exception: the server goes on and starts

    def test_a_half_written_zip_is_not_left_there(self):
        def part(tmp, *_):
            tmp.write_bytes(b"half")
            raise OSError(28, "No space left on device")

        with mock.patch.object(backup, "_write_zip", part), self.assertRaises(OSError):
            backup.make_zip(config.BACKUP_DIR)
        self.assertEqual(list(config.BACKUP_DIR.iterdir()), [])

    def test_the_daily_backup_goes_on_after_any_error(self):
        tries = []

        def run(reason):
            tries.append(reason)
            raise [OSError("disk"), KeyError("id"), backup.BackupError("no")][len(tries) % 3]

        class Stop(BaseException):
            pass

        wake = mock.Mock(wait=mock.Mock(side_effect=[None, None, None, None, Stop]))
        with mock.patch.object(backup, "run", run), mock.patch.object(backup, "_due", return_value=True), mock.patch.object(backup, "_wake", wake):
            with mock.patch.object(backup.threading, "Thread") as thread:
                backup.start_background()
            with self.assertRaises(Stop):
                thread.call_args.kwargs["target"]()
        self.assertEqual(len(tries), 4)

    def test_a_failed_backup_is_reported_and_tried_again(self):
        with mock.patch.object(config, "VERSION", "1.1.0"):
            with mock.patch.object(backup, "make_zip", side_effect=OSError("disk full")):
                self.assertIsNone(backup.before_new_version())
            self.assertIn("disk full", backup.status()["error"])
            self.assertIsNotNone(backup.before_new_version(), "tried again at the next start")

    def test_a_damaged_or_strange_backup_is_refused(self):
        bad = config.BACKUP_DIR / "wax-player-backup-20260101-030000.zip"
        config.BACKUP_DIR.mkdir(exist_ok=True)
        bad.write_bytes(b"not a zip")
        with self.assertRaises(backup.BackupError):
            backup.restore(bad, exit_after=None)
        with zipfile.ZipFile(bad, "w") as z:
            z.writestr("manifest.json", '{"app": "wax-player"}')
            z.writestr("user.db", "garbage")
        with self.assertRaises(backup.BackupError):
            backup.restore(bad, exit_after=None)
        with zipfile.ZipFile(bad, "w") as z:
            z.writestr("manifest.json", '{"app": "wax-player"}')
            z.writestr("../../escape.db", "x")
            z.writestr("user.db", "x")
        with self.assertRaises(backup.BackupError):
            backup.restore(bad, exit_after=None)
        good = backup.make_zip(config.BACKUP_DIR)
        for manifest in ("{not json", '["wax-player"]'):  # a good database, but a manifest that cannot be read
            with zipfile.ZipFile(bad, "w") as z, zipfile.ZipFile(good) as g:
                z.writestr("user.db", g.read("user.db"))
                z.writestr("manifest.json", manifest)
            with self.assertRaises(backup.BackupError):
                backup.restore(bad, exit_after=None)
        self.assertFalse((self.data / backup.PENDING).exists(), "nothing pending: it would be applied at the next start")
        with self.assertRaises(backup.BackupError):
            backup.local_file("../settings.json")

    def test_the_api(self):
        httpd = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        threading.Thread(target=httpd.serve_forever, daemon=True).start()
        self.addCleanup(httpd.shutdown)
        base = f"http://127.0.0.1:{httpd.server_address[1]}"

        def call(path, body=None, headers=None):
            data = json.dumps(body).encode() if body is not None else None
            req = urllib.request.Request(base + path, data=data, headers={"Content-Type": "application/json", **(headers or {})})
            try:
                with urllib.request.urlopen(req) as r:
                    return r.status, r.read(), r.headers
            except urllib.error.HTTPError as e:
                return e.code, e.read(), e.headers

        status, body, _ = call("/api/backup/now", {})
        self.assertEqual(status, 200)
        name = json.loads(body)["backups"][0]["name"]
        status, body, headers = call(f"/api/backup/download/{name}")
        self.assertEqual((status, headers["Content-Type"], body[:2]), (200, "application/zip", b"PK"))
        self.assertEqual(call("/api/backup/now", {}, {"Cf-Connecting-Ip": "1.2.3.4"})[0], 403, "never through the tunnel")
        self.assertEqual(call(f"/api/backup/download/{name}", headers={"Cf-Ray": "x"})[0], 403)
        self.assertEqual(call("/api/backup/restore", {"name": name, "confirm": "yes"})[0], 400, "the word must be typed")
        self.assertEqual(call("/api/backup/settings", {"keep": 7})[0], 400)
        status, body, _ = call("/api/backup")
        self.assertEqual((status, json.loads(body)["settings"]["keep"]), (200, 30))

    def test_a_try_later_than_now_was_made_with_a_wrong_clock(self):
        now = time.time()
        self.assertTrue(backup._due(now, "00:00", now + 400 * 86400))

    def test_one_try_a_day_also_when_the_settings_cannot_be_written(self):
        now = time.time()
        with mock.patch.object(renderers, "_write", side_effect=OSError(28, "No space left on device")), mock.patch.object(backup, "_tried", 0.0):
            backup.run("daily")
            self.assertFalse(backup._due(time.time(), "00:00", backup.status().get("last_try"), backup._tried))
            self.assertGreaterEqual(backup._tried, now)

    def test_a_wrong_value_does_not_end_the_daily_backup(self):
        renderers.save_settings(backup_status={"last_try": "yesterday"}, backup="often")
        self.assertEqual(backup.save_settings(keep=5)["keep"], 5)
        died, looked = [], threading.Event()
        real, real_due = backup.status, backup._due
        seen = lambda: looked.set() or real()  # noqa: E731
        with mock.patch.object(threading, "excepthook", lambda a: died.append(a.exc_value)), mock.patch.object(threading, "Thread") as made:
            backup.start_background()
            loop = made.call_args.kwargs["target"]
        waits = iter([None])
        with (
            mock.patch.object(backup, "_wake", mock.Mock(wait=lambda timeout: next(waits))),
            mock.patch.object(backup, "run") as run,
            mock.patch.object(backup, "_due", lambda now, at, *tries: real_due(now, "00:00", *tries)),
            mock.patch.object(backup, "_tried", 0.0),
            mock.patch.object(backup, "status", seen),
        ):
            with self.assertRaises(StopIteration):  # it would look again
                loop()
        self.assertTrue(looked.is_set())
        run.assert_called_once_with("daily")

    def test_what_a_killed_backup_left_goes_after_a_day(self):
        d = backup.local_dir()
        d.mkdir(exist_ok=True)
        old, new, other = d / ".wax-player-backup-20260101-000000.zip.part", d / ".wax-player-backup-20260102-000000.zip.part", d / ".wax-player-mine.zip.part"
        for f in (old, new, other):
            f.write_bytes(b"x")
        for f in (old, other):
            os.utime(f, (1, 1))
        backup.make_zip(d)
        self.assertEqual([f.exists() for f in (old, new, other)], [False, True, True])

    def test_the_page_waits_for_the_drive_once_a_minute(self):
        asked = mock.Mock(side_effect=gdrive.DriveError("not reached"))
        self.addCleanup(backup._drive_cache.clear)
        on = {**backup.settings(), "drive_on": True}
        with (
            mock.patch.object(gdrive, "list_backups", asked),
            mock.patch.object(gdrive, "connected", lambda: True),
            mock.patch.object(backup, "settings", lambda: on),
        ):
            self.assertEqual([backup.list_drive(), backup.list_drive()], [([], "not reached")] * 2)
        asked.assert_called_once_with(wait=10)
        listed = [{"id": "x", "name": "wax-player-backup-20260101-000000.zip"}]
        with mock.patch.object(gdrive, "list_backups", lambda wait=0: listed), mock.patch.object(gdrive, "connected", lambda: True):
            with mock.patch.object(backup, "settings", lambda: on):
                self.assertEqual(backup.list_drive()[1], "not reached")
                with mock.patch.object(gdrive, "changes", gdrive.changes + 1):
                    self.assertEqual((len(backup.list_drive()[0]), backup.list_drive()[1]), (1, ""), "connected anew")


class BackupEdgesTest(BackupTest):
    """What is refused, and what is kept when something fails."""

    def zipped(self, manifest, name="x.zip"):
        p = Path(self.tmp.name) / name
        with zipfile.ZipFile(p, "w") as z:
            z.writestr("manifest.json", manifest)
            z.writestr("user.db", b"")
        return p

    def test_what_the_settings_file_says_wrong_is_not_believed(self):
        renderers.save_settings(backup={"time": "24:00"}, backup_status=[1])
        self.assertEqual(backup.settings()["time"], backup.DEFAULTS["time"])
        self.assertEqual(backup.status(), {"running": False})
        backup._set_status(error="x")
        self.assertEqual(backup.status(), {"running": False, "error": "x"})
        backup.save_settings(dir="  ")
        self.assertEqual((backup.settings()["dir"], backup.local_dir()), ("", config.BACKUP_DIR))

    def test_keeping_all_removes_none_and_the_newest_by_name_stay(self):
        config.BACKUP_DIR.mkdir()
        names = [f"{backup.PREFIX}2020010{n}-000000.zip" for n in (1, 2, 3)]
        for name in [*names, f"{backup.PREFIX}notes.zip"]:
            (config.BACKUP_DIR / name).write_bytes(b"x")
        self.assertEqual(backup.prune(config.BACKUP_DIR, 0), 0)
        self.assertEqual(backup.prune(config.BACKUP_DIR, 2), 1)
        self.assertEqual(sorted(p.name for p in config.BACKUP_DIR.iterdir()), sorted([*names[1:], f"{backup.PREFIX}notes.zip"]))
        (config.BACKUP_DIR / f"{backup.PREFIX}20200104-000000.zip").mkdir()
        self.assertEqual(sorted(backup._local_files()), names[1:], "no folder and no other file")
        with mock.patch.object(backup, "local_dir", return_value=config.BACKUP_DIR / "nothing"):
            self.assertEqual(sorted(backup._local_files()), names[1:])

    def test_on_the_drive_only_our_own_backups_are_removed_and_listed(self):
        files = [{"name": f"{backup.PREFIX}2020010{n}-000000.zip", "id": str(n)} for n in (3, 1, 2)]
        files += [{"name": "holiday.zip", "id": "h"}, {"name": f"{backup.PREFIX}old.zip", "id": "o"}]
        files += [{"name": f"{backup.SAFETY_PREFIX}20190101-000000.zip", "id": "s"}]
        with mock.patch.object(backup.gdrive, "list_backups", return_value=files), mock.patch.object(backup.gdrive, "delete") as delete:
            self.assertEqual(backup.prune_drive(0), 0)
            delete.assert_not_called()
            self.assertEqual(backup.prune_drive(1), 2)
        self.assertEqual([c.args[0] for c in delete.call_args_list], ["1", "2"])
        backup.save_settings(drive_on=True)
        backup._drive_cache.clear()
        self.addCleanup(backup._drive_cache.clear)
        with mock.patch.object(backup.gdrive, "connected", return_value=False), mock.patch.object(backup.gdrive, "list_backups") as listed:
            self.assertEqual(backup.list_drive(), ([], ""))
            listed.assert_not_called()
        with mock.patch.object(backup.gdrive, "connected", return_value=True), mock.patch.object(backup.gdrive, "list_backups", return_value=files):
            self.assertNotIn("h", [f["id"] for f in backup.list_drive()[0]])
        self.assertEqual(backup._created("none"), 0.0)

    def test_a_zip_with_a_file_out_of_place_is_not_unpacked(self):
        for name in ("/etc/x", "../x", "a/../x", "a/b/c", "a b"):
            p = self.zipped('{"app": "wax-player"}')
            with zipfile.ZipFile(p, "a") as z:
                z.writestr(zipfile.ZipInfo(name), b"")
            into = Path(self.tmp.name) / "into"
            with self.assertRaisesRegex(backup.BackupError, "unexpected files", msg=name):
                backup._check(p, into)
            self.assertFalse(into.exists(), name)
        p = self.zipped('{"app": "wax-player"}')
        with zipfile.ZipFile(p, "w") as z:
            z.writestr("user.db", b"")
        with self.assertRaisesRegex(backup.BackupError, "not a Wax Player backup"):
            backup._check(p, into)

    def test_the_daily_backup_runs_only_when_something_is_on_and_it_is_due(self):
        class Stop(BaseException):
            pass

        with mock.patch.object(backup.threading, "Thread") as thread:
            backup.start_background()
        loop = thread.call_args.kwargs["target"]
        for local, drive, due, runs in ((False, False, True, 0), (False, True, True, 1), (True, False, False, 0), (True, False, True, 1)):
            with (
                mock.patch.object(backup, "_wake", mock.Mock(wait=mock.Mock(side_effect=[None, Stop]))),
                mock.patch.object(backup, "settings", return_value={"local_on": local, "drive_on": drive, "time": "03:00"}),
                mock.patch.object(backup, "_due", return_value=due),
                mock.patch.object(backup, "run") as run,
                self.assertRaises(Stop),
            ):
                loop()
            self.assertEqual(run.call_count, runs, (local, drive, due))

    def test_the_library_and_the_drive_are_switched_in_the_settings(self):
        s = backup.save_settings(include_library=True, drive_on=True)
        self.assertEqual((s["include_library"], s["drive_on"]), (True, True))
        with self.assertRaisesRegex(ValueError, "keep must be"):
            backup.save_settings(drive_keep=7)
        self.assertEqual(backup.settings()["drive_keep"], backup.DEFAULTS["drive_keep"])

    def test_a_folder_that_cannot_be_used_is_not_chosen(self):
        taken = Path(self.tmp.name) / "a-file"
        taken.write_text("x")
        with self.assertRaisesRegex(ValueError, "cannot use"):
            backup.save_settings(dir=str(taken / "sub"))
        with mock.patch.object(backup.os, "access", return_value=False), self.assertRaisesRegex(ValueError, "not writable"):
            backup.save_settings(dir=str(Path(self.tmp.name) / "ok"))
        self.assertEqual(backup.settings()["dir"], "")

    def test_a_restore_waits_only_with_its_manifest(self):
        pending = self.data / backup.PENDING
        pending.mkdir()
        self.assertFalse(backup.restore_waits())
        (pending / "manifest.json").write_text("{}")
        self.assertTrue(backup.restore_waits())

    def test_a_database_without_covers_has_none_to_keep(self):
        old = Path(self.tmp.name) / "old.db"
        sqlite3.connect(old).close()
        self.assertEqual(backup._chosen_cover_files(old), [])

    def test_a_zip_of_another_program_is_not_restored(self):
        for manifest in ('{"app": "other"}', "[1]"):
            shutil.rmtree(config.BACKUP_DIR, ignore_errors=True)  # else the second copy before waits for a new second
            with self.assertRaisesRegex(backup.BackupError, "not a Wax Player backup") as e:
                backup.restore(self.zipped(manifest), exit_after=None)
            self.assertEqual(e.exception.status, 409)
        self.assertFalse((self.data / backup.PENDING).exists())
        self.assertFalse((self.data / backup.UNPACKING).exists())

    def test_a_zip_without_its_database_is_not_restored(self):
        p = Path(self.tmp.name) / "half.zip"
        with zipfile.ZipFile(p, "w") as z:
            z.writestr("manifest.json", '{"app": "wax-player"}')
        with self.assertRaisesRegex(backup.BackupError, "not a Wax Player backup"):
            backup.restore(p, exit_after=None)

    def test_nothing_is_restored_inside_another_program(self):
        with mock.patch.object(backup, "may_restart", False), self.assertRaisesRegex(backup.BackupError, "another program"):
            backup.restore(self.zipped("{}"), exit_after=None)
        self.assertFalse(config.BACKUP_DIR.exists(), "not even the copy before")

    def test_a_restore_starts_again_after_the_answer(self):
        p = backup.make_zip(config.BACKUP_DIR)
        with mock.patch.object(backup.threading, "Timer") as timer:
            answer = backup.restore(p, exit_after=2.0)
        self.assertTrue(answer["restarting"])
        timer.assert_called_once_with(2.0, backup._restart)
        timer.return_value.start.assert_called_once_with()

    def test_the_drive_that_cannot_be_read_restores_nothing(self):
        backup.save_settings(drive_on=True)
        listed = {"name": "wax-player-backup-20260101-030000.zip", "id": "1", "size": "3"}
        with mock.patch.object(gdrive, "connected", return_value=True), mock.patch.dict(backup._drive_cache, {"at": time.time(), "error": "old"}):
            with mock.patch.object(gdrive, "list_backups", side_effect=gdrive.DriveError("not reached")), self.assertRaises(backup.BackupError) as e:
                backup.restore_drive("1", exit_after=None)
            self.assertEqual((e.exception.status, str(e.exception)), (502, "not reached"), "an old failure is asked about again")
            backup._drive_cache.clear()
            with (
                mock.patch.object(gdrive, "list_backups", return_value=[listed]),
                mock.patch.object(gdrive, "download", side_effect=gdrive.DriveError("revoked", 401)),
                mock.patch.object(backup, "restore") as restore,
                self.assertRaises(backup.BackupError) as e,
            ):
                backup.restore_drive("1", exit_after=None)
            self.assertEqual(e.exception.status, 401)
            restore.assert_not_called()

    def test_a_restart_follows_a_restore_that_brought_other_settings_of_the_start(self):
        with mock.patch.object(backup, "apply_pending", return_value=True), mock.patch.object(backup, "_restart") as restart:
            with mock.patch.object(backup, "_env_file", side_effect=[b"a", b"b"]):
                backup.at_start()
            restart.assert_called_once_with()
            with mock.patch.object(backup, "_env_file", side_effect=[b"a", b"a"]):
                backup.at_start()
            restart.assert_called_once_with()
        self.assertEqual(backup._env_file(), b"")

    def test_a_disk_that_cannot_keep_a_file_stops_the_restore_and_a_share_does_not(self):
        folder = Path(self.tmp.name) / "unpacked"
        folder.mkdir()
        (folder / "user.db").write_bytes(b"x")
        with mock.patch.object(backup.os, "fsync", side_effect=OSError(backup.errno.EIO, "broken")), self.assertRaises(OSError):
            backup._on_disk(folder, files=True)
        with mock.patch.object(backup.os, "fsync", side_effect=OSError(backup.errno.EINVAL, "no")):
            backup._on_disk(folder, files=True)
        with mock.patch.object(backup.os, "open", side_effect=OSError), mock.patch.object(backup.os, "fsync") as fsync:
            backup._on_disk(folder)
        fsync.assert_not_called()

    def test_a_library_that_cannot_be_marked_is_said(self):
        library = self.data / "library.db"
        out = io.StringIO()
        with mock.patch.object(backup.sqlite3, "connect", side_effect=sqlite3.OperationalError("locked")), contextlib.redirect_stdout(out):
            self.assertTrue(library.is_file())
            backup._regroup_next_scan()
        self.assertIn("grouped again at the next change only: locked", out.getvalue())


for name in [n for n in vars(BackupTest) if n.startswith("test_")]:
    setattr(BackupEdgesTest, name, None)


if __name__ == "__main__":
    unittest.main()
