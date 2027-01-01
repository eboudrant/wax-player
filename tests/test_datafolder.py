"""The data folder is looked at before the start (server/datafolder.py): said once and in plain words, never a loop of tracebacks."""

import contextlib
import errno
import io
import os
import re
import sqlite3
import subprocess
import sys
import tempfile
import threading
import unittest
from pathlib import Path
from unittest import mock

from server import datafolder, start

ROOT = Path(__file__).parent.parent
ROOT_USER = hasattr(os, "geteuid") and os.geteuid() == 0


def once(error: OSError):
    """In place of datafolder.refused: refused at the first look, not at the next one."""
    looks = iter([error, None])
    return lambda *_: next(looks)


class DataFolder(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory(ignore_cleanup_errors=True)
        self.addCleanup(tmp.cleanup)
        self.data = Path(tmp.name) / "data"
        self.data.mkdir()

    def shut(self, path: Path, mode: int = 0o500):
        was = path.stat().st_mode
        path.chmod(mode)
        self.addCleanup(path.chmod, was)

    def wait(self, *then, **kw) -> str:
        """What is said until it starts. `then`: what happens in each pause; one pause more is a failure."""
        steps, out = iter(then), io.StringIO()
        with contextlib.redirect_stdout(out):
            datafolder.wait(self.data, sleep=lambda _: next(steps)(), **kw)
        return out.getvalue()

    def test_a_folder_that_is_all_right_is_left_as_it_was_and_nothing_is_said(self):
        (self.data / "art").mkdir()
        (self.data / "user.db").write_bytes(b"mine")
        self.assertEqual(self.wait(), "")
        self.assertEqual(sorted(p.name for p in self.data.iterdir()), ["art", "user.db"])
        self.assertEqual((self.data / "user.db").read_bytes(), b"mine")

    def test_a_new_folder_is_made(self):
        self.data = self.data / "new" / "data"
        self.assertEqual(self.wait(), "")
        self.assertEqual(list(self.data.iterdir()), [])

    @unittest.skipIf(ROOT_USER, "root may write everywhere")
    def test_a_folder_that_may_not_be_written_in_is_said_once_and_it_starts_when_it_may(self):
        self.shut(self.data)
        with mock.patch.object(datafolder, "_in_a_container", return_value=True):
            said = self.wait(lambda: None, lambda: None, lambda: self.data.chmod(0o700))
        self.assertEqual(said.count("may not write in its data folder"), 1)
        for words in (str(self.data), f"user {os.getuid()}, group {os.getgid()}", "Control Panel > Shared Folder", "Nothing was changed", "starts"):
            self.assertIn(words, said)
        self.assertEqual(list(self.data.iterdir()), [])

    @unittest.skipIf(ROOT_USER, "root may write everywhere")
    def test_the_databases_in_it_are_looked_at_too(self):
        (self.data / "user.db").write_bytes(b"mine")
        self.shut(self.data / "user.db", 0o400)
        said = self.wait(lambda: (self.data / "user.db").chmod(0o600))
        self.assertIn("may not change user.db", said)

    @unittest.skipIf(ROOT_USER, "root may read everything")
    def test_the_settings_file_is_to_be_read_and_no_more(self):
        env = self.data / ".env"
        env.write_text("BONJOUR=0\n")
        self.shut(env, 0o400)
        self.assertEqual(self.wait(), "")
        env.chmod(0)
        self.assertIn("may not read .env", self.wait(lambda: env.chmod(0o600)))

    @unittest.skipIf(ROOT_USER, "root may write everywhere")
    def test_a_folder_inside_that_is_shut_is_said_and_it_starts(self):
        for name in ("art", "queues", "meters"):
            (self.data / name).mkdir()
        self.shut(self.data / "art")
        self.shut(self.data / "queues")
        said = self.wait()
        self.assertIn("may not write in art, queues, in its data folder", said)
        self.assertNotIn("looks again", said)

    def _full(self):
        return mock.patch.object(datafolder, "refused", side_effect=once(OSError(errno.ENOSPC, "No space left on device")))

    def test_a_full_disk_waits_when_there_is_nothing_yet(self):
        with self._full():
            said = self.wait(lambda: None)
        self.assertIn("is full", said)
        self.assertIn("looks again", said)

    def test_a_full_disk_with_data_starts_as_before(self):
        for name in datafolder.DATABASES:
            (self.data / name).touch()
        with self._full():
            said = self.wait()
        self.assertIn("is full", said)
        self.assertNotIn("looks again", said)
        with self._full():  # but not when they did not open
            self.assertIn("looks again", self.wait(lambda: None, opened=False))

    def test_a_disk_that_fails_in_another_way(self):
        with mock.patch.object(datafolder, "refused", side_effect=once(OSError(errno.EROFS, "Read-only file system"))):
            self.assertIn("Read-only file system", self.wait(lambda: None))

    @unittest.skipIf(ROOT_USER, "root may write everywhere")
    def test_the_real_server_waits_without_a_traceback(self):
        self.shut(self.data)
        env = {**os.environ, "PYTHONUNBUFFERED": "1"}  # and it ends by itself should it never say it
        server = subprocess.Popen(
            [sys.executable, str(ROOT / "server.py"), "--data", str(self.data), "--offline"],
            stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, env=env,
        )  # fmt: skip
        late = threading.Timer(30, server.kill)
        late.start()
        try:
            said = ""
            while "looks again" not in said and (line := server.stdout.readline()):
                said += line
            self.assertIsNone(server.poll())
        finally:
            late.cancel()
            server.terminate()
            said += server.communicate(timeout=10)[0]
        self.assertIn("may not write in its data folder", said)
        self.assertIn("stopped", said)
        self.assertNotIn("Traceback", said)

    @unittest.skipIf(ROOT_USER, "root may write everywhere")
    def test_a_library_that_may_only_be_read_starts_as_before(self):
        for name in datafolder.DATABASES:
            (self.data / name).touch()
        self.shut(self.data / "library.db", 0o400)
        self.assertNotIn("looks again", said := self.wait())
        self.assertIn("may not write in library.db", said)
        (self.data / "library.db").chmod(0)
        self.assertIn("may not read library.db", self.wait(lambda: (self.data / "library.db").chmod(0o600)))

    def test_where_nothing_may_be_taken_away_it_starts(self):
        with mock.patch.object(Path, "unlink", side_effect=PermissionError(errno.EACCES, "no")):
            self.assertEqual(self.wait(), "")

    def test_the_images_own_user_is_told_to_name_one(self):
        with mock.patch.object(datafolder, "_in_a_container", return_value=True), mock.patch.object(os, "getuid", return_value=999, create=True):
            said = "\n".join(datafolder._what_to_do(self.data))
        self.assertLess(said.index("id <name>"), said.index("PUID=<uid>"))
        self.assertNotIn("Shared Folder", said)

    def test_databases_that_do_not_open_for_want_of_room_are_opened_again(self):
        connect = mock.Mock(side_effect=[sqlite3.OperationalError("database or disk is full"), None])
        with (
            mock.patch.object(start.config, "DATA_DIR", self.data),
            mock.patch.object(start.database, "connect", connect),
            mock.patch.object(datafolder, "refused", return_value=OSError(errno.ENOSPC, "full")),
            mock.patch.object(datafolder, "wait") as wait,
        ):
            start._open(own=True)
            wait.assert_called_once_with(self.data, opened=False)
            self.assertEqual(connect.call_count, 2)
            connect.side_effect = sqlite3.OperationalError("database or disk is full")
            with self.assertRaises(sqlite3.OperationalError):  # inside another program: that one is told, and not held up
                start._open(own=False)
            wait.assert_called_once()
        connect.side_effect = sqlite3.OperationalError("something else")
        with mock.patch.object(start.database, "connect", connect), self.assertRaises(sqlite3.OperationalError):
            start._open(own=True)

    def test_every_name_in_the_data_folder_is_known_here(self):
        names = {n for f in (ROOT / "server").glob("*.py") for n in re.findall(r'DATA_DIR / "([^"]+)"', f.read_text())}
        self.assertGreater(len(names), 10)
        self.assertEqual(names - {*datafolder.OWNERS, *datafolder.OTHERS, datafolder.SETTINGS, "queue.json", "update-nas"}, set())


class AnswersTest(unittest.TestCase):
    def test_a_folder_that_may_not_even_be_looked_at_counts_as_there(self):
        def shut():
            raise PermissionError(13, "no")

        self.assertTrue(datafolder._is(shut))
        self.assertFalse(datafolder._is(lambda: False))

    def test_the_advice_is_for_where_the_server_runs(self):
        folder = Path("/somewhere/data")
        with mock.patch.object(datafolder, "_in_a_container", return_value=False):
            self.assertIn("Give that user the right", datafolder._what_to_do(folder)[0])
        with mock.patch.object(datafolder, "_in_a_container", return_value=True):
            with mock.patch.object(datafolder.os, "getuid", return_value=datafolder.IMAGE_USER):
                self.assertIn("PUID", "".join(datafolder._what_to_do(folder)))
            with mock.patch.object(datafolder.os, "getuid", return_value=501):
                self.assertIn("File Station", "".join(datafolder._what_to_do(folder)))

    def test_any_other_trouble_with_the_folder_is_said_and_nothing_starts(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        with mock.patch.object(datafolder, "refused", return_value=OSError(errno.EIO, "Input/output error")):
            start, said = datafolder.look(Path(tmp.name))
        self.assertFalse(start)
        self.assertEqual(said[1], "The system says: Input/output error.")


if __name__ == "__main__":
    unittest.main()
