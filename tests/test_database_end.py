"""The end of the database in a process (server/database.py close)."""

import sqlite3
import tempfile
import threading
import time
import unittest
from pathlib import Path

from server import database


class End(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.addCleanup(setattr, database, "_conn", None)
        self.file = Path(self.tmp.name) / "library.db"
        database.connect(self.file)

    def test_nothing_opens_it_again_but_connect(self):
        database.close()
        database.close()  # twice does no harm
        with self.assertRaises(sqlite3.ProgrammingError):
            database.query("SELECT 1")
        with self.assertRaises(sqlite3.ProgrammingError), database.lock():
            database.conn().execute("SELECT 1")
        self.assertEqual([f.name for f in Path(self.tmp.name).iterdir() if f.name.endswith(("-wal", "-shm"))], [])
        database.connect(self.file)
        self.assertEqual(database.query("SELECT 1 AS n"), [{"n": 1}])

    def test_one_that_was_never_opened_stays_so(self):
        database.conn().close()
        database._conn = None
        database.close()
        with self.assertRaises(sqlite3.ProgrammingError):
            database.query("SELECT 1")

    def test_it_waits_for_who_is_using_it(self):
        inside, done = threading.Event(), []

        def work():
            with database.lock():
                inside.set()
                time.sleep(0.2)
                database.conn().execute("SELECT 1")
                done.append(True)

        t = threading.Thread(target=work)
        t.start()
        inside.wait(5)
        database.close()
        self.assertEqual(done, [True])
        t.join(5)

    def test_what_was_not_kept_is_taken_back(self):
        database.conn().execute("CREATE TABLE things (n)")
        database.conn().commit()
        database.conn().execute("INSERT INTO things VALUES (1)")
        database.close()
        database.connect(self.file)
        self.assertEqual(database.query("SELECT n FROM things"), [])


if __name__ == "__main__":
    unittest.main()
