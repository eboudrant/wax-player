"""The data folder is looked at before the start (server/datafolder.py): said once and in plain words, never a loop of tracebacks."""

import contextlib
import errno
import io
import os
import re
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock

from server import datafolder

ROOT = Path(__file__).parent.parent
ROOT_USER = hasattr(os, "geteuid") and os.geteuid() == 0


def once(error: OSError):
    """In place of datafolder.refused: refused at the first look, not at the next one."""
    looks = iter([error, None])
    return lambda _: next(looks)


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
            self.assertIn("looks again", self.wait(lambda: None, full_will_do=False))

    def test_a_disk_that_fails_in_another_way(self):
        with mock.patch.object(datafolder, "refused", side_effect=once(OSError(errno.EROFS, "Read-only file system"))):
            self.assertIn("Read-only file system", self.wait(lambda: None))

    @unittest.skipIf(ROOT_USER, "root may write everywhere")
    def test_the_real_server_waits_without_a_traceback(self):
        self.shut(self.data)
        env = {**os.environ, "PYTHONUNBUFFERED": "1"}
        server = subprocess.Popen(
            [sys.executable, str(ROOT / "server.py"), "--data", str(self.data), "--offline"],
            stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, env=env,
        )  # fmt: skip
        try:
            said = ""
            while "looks again" not in said and (line := server.stdout.readline()):
                said += line
            self.assertIsNone(server.poll())
        finally:
            server.terminate()
            said += server.communicate(timeout=10)[0]
        self.assertIn("may not write in its data folder", said)
        self.assertNotIn("Traceback", said)

    def test_every_name_in_the_data_folder_is_known_here(self):
        names = {n for f in (ROOT / "server").glob("*.py") for n in re.findall(r'DATA_DIR / "([^"]+)"', f.read_text())}
        self.assertGreater(len(names), 10)
        self.assertEqual(names - {*datafolder.FILES, *datafolder.OTHERS, ".env", "queue.json", "update-nas"}, set())


if __name__ == "__main__":
    unittest.main()
