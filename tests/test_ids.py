"""Ids of tracks and albums: never given to other music, also in a library made by an earlier version."""

import sqlite3
import unittest

from server import albumsets, database, player, scanner
from tests.test_albumsets import SetsCase, add_album


def remove_album(folder):
    database.conn().execute("DELETE FROM tracks WHERE folder = ?", (folder,))
    database.conn().commit()
    scanner.rebuild_albums()


def as_before(path):
    """The library as an earlier version made it: the same rows, ids that are used again."""
    c = sqlite3.connect(path)
    c.execute("DROP VIEW tracks_shown")
    for t in ("tracks", "albums"):
        sql = c.execute("SELECT sql FROM sqlite_master WHERE name = ?", (t,)).fetchone()[0]
        indexes = [r[0] for r in c.execute("SELECT sql FROM sqlite_master WHERE type = 'index' AND tbl_name = ? AND sql IS NOT NULL", (t,))]
        c.execute(sql.replace(" AUTOINCREMENT", "").replace(t, f"{t}_old", 1))
        c.execute(f"INSERT INTO {t}_old SELECT * FROM {t}")
        c.execute(f"DROP TABLE {t}")
        c.execute(f"ALTER TABLE {t}_old RENAME TO {t}")
        for i in indexes:
            c.execute(i)
    c.executescript(database.SEARCH_SCHEMA)
    c.commit()
    c.close()


class IdsTest(SetsCase):
    def setUp(self):
        super().setUp()
        self.addCleanup(lambda: database.conn().close())

    def rows(self):
        c = database.conn()
        return {t: [tuple(r) for r in c.execute(f"SELECT * FROM {t} ORDER BY 1")] for t in ("tracks", "albums", "set_discs")}

    def indexes(self):
        return {r[0] for r in database.conn().execute("SELECT name FROM main.sqlite_master WHERE type = 'index' AND sql IS NOT NULL")}

    def reopen(self):
        database.connect(self.root / "library.db", self.root / "user.db")

    def make_old(self):
        database.conn().commit()
        database.conn().execute("PRAGMA wal_checkpoint(TRUNCATE)")
        as_before(self.root / "library.db")
        self.assertNotIn("AUTOINCREMENT", self.sql("tracks") + self.sql("albums"))

    def sql(self, table):
        c = sqlite3.connect(self.root / "library.db")
        try:
            return c.execute("SELECT sql FROM sqlite_master WHERE name = ?", (table,)).fetchone()[0]
        finally:
            c.close()

    def check_new_ids(self):
        """The newest album removed, another added: other ids, and a queue that does not turn into it."""
        add_album("Last/One", "Last one", "Zed", 2022, ["Gone"])
        scanner.rebuild_albums()
        album, track = self.id("Last one"), self.track("Gone")
        p = player.Player(queue_file=self.root / "queue.json", poll=False)
        p.queue = player._entries([track])
        self.assertEqual([i["title"] for i in p.queue_view()["items"]], ["Gone"])
        remove_album("Last/One")
        add_album("Next/One", "Next one", "Zed", 2023, ["Other"])
        scanner.rebuild_albums()
        self.assertGreater(self.id("Next one"), album)
        self.assertGreater(self.track("Other"), track)
        self.assertIsNone(database.get_album(album))
        self.assertEqual(p.queue_view()["items"], [])

    def test_a_removed_id_is_not_given_again(self):
        self.check_new_ids()

    def test_an_older_library_keeps_every_row_and_id(self):
        self.group()
        before, indexes = self.rows(), self.indexes()
        database.rebuild_search_index()
        found = database.search_tracks("Dawn")
        self.make_old()
        self.reopen()
        self.assertEqual(self.rows(), before)
        self.assertEqual(self.indexes(), indexes)
        self.assertEqual(database.search_tracks("Dawn"), found)
        self.assertIn("AUTOINCREMENT", self.sql("tracks"))
        self.assertIn("AUTOINCREMENT", self.sql("albums"))
        self.check_new_ids()

    def test_only_once(self):
        self.make_old()
        self.reopen()
        changes = []
        database.conn().set_trace_callback(changes.append)
        database._never_reuse_ids(database.conn())
        database.conn().set_trace_callback(None)
        self.assertEqual([s for s in changes if not s.startswith("SELECT")], [])

    def test_stopped_halfway_nothing_changed(self):
        self.make_old()
        c = sqlite3.connect(self.root / "library.db")
        self.addCleanup(c.close)
        before = c.execute("SELECT type, name, sql FROM sqlite_master ORDER BY name").fetchall(), c.execute("SELECT * FROM tracks").fetchall()
        # stopped as the second table is made: the first one is already changed
        c.set_authorizer(lambda what, name, *_: sqlite3.SQLITE_DENY if what == sqlite3.SQLITE_CREATE_TABLE and name == "albums_new" else sqlite3.SQLITE_OK)
        with self.assertRaises(sqlite3.DatabaseError):
            database._never_reuse_ids(c)
        c.set_authorizer(None)
        self.assertEqual(
            (c.execute("SELECT type, name, sql FROM sqlite_master ORDER BY name").fetchall(), c.execute("SELECT * FROM tracks").fetchall()), before
        )
        c.close()
        self.reopen()
        self.assertIn("AUTOINCREMENT", self.sql("albums"))

    def test_an_album_in_a_set_keeps_its_id(self):
        """The newest album goes into a set, then the library is converted: a new album does not take its id, and it has it again after."""
        add_album("Last/One", "Last one", "Zed", 2022, ["Gone"])
        scanner.rebuild_albums()
        inside = self.id("Last one")
        self.group(("ORBITS: First Light", "Last one"))
        database.conn().execute("DELETE FROM albums WHERE id > ?", (inside,))  # the set's own row, made again by the next grouping
        self.make_old()
        self.reopen()
        scanner.rebuild_albums()
        add_album("Next/One", "Next one", "Zed", 2023, ["Other"])
        scanner.rebuild_albums()
        self.assertNotEqual(self.id("Next one"), inside)
        sid = database.query("SELECT id FROM u.album_sets")[0]["id"]
        albumsets.ungroup(sid)
        self.assertEqual(self.id("Last one"), inside)


if __name__ == "__main__":
    unittest.main()
