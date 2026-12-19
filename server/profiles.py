"""
wax-player: profiles, the people who listen (one library, each with their own likes, history and plays)
The first profile is "main": everything recorded before profiles is its own. Other ids are random and never reused,
since browsers remember them. Tags stay shared, each remembers who added it (u.album_tags.added_by).

A request is about the profile its page sends (header X-Wax-Profile, or ?profile=); without one, or with one that does
not exist, it is main. The handler sets it for the request (`use`), and SQL reads it with wax_profile(), a function of the
connection: every query on u.likes, u.plays or u.listens names the profile (tests/test_profiles.py checks it); one meant
for every profile says so in an SQL comment, /* every profile */. Code running outside a request (the player recording
what plays) passes the profile itself: a queue entry knows who put it there (player.Entry.by).

Not a lock: anyone who can open wax-player can choose any profile.
"""

from __future__ import annotations

import contextlib
import contextvars
import time

MAIN = "main"
VERSION = 2  # u.user_version once this migration ran (1: the history's copy of old plays, server/history.py)

PROFILES_SCHEMA = """
CREATE TABLE IF NOT EXISTS u.profiles (
    id       TEXT PRIMARY KEY,
    name     TEXT NOT NULL,
    color    TEXT NOT NULL DEFAULT '',
    can_edit INTEGER NOT NULL DEFAULT 0,  -- 0: listen and tag only (the first profile can always edit)
    created  REAL NOT NULL
);
"""

_current: contextvars.ContextVar[str] = contextvars.ContextVar("wax_profile", default=MAIN)
_known: set[str] = {MAIN}


def current() -> str:
    """The profile of the request being answered (main outside a request)."""
    return _current.get()


@contextlib.contextmanager
def use(profile: str):
    """Answer as `profile`: what is read and written in this block is theirs."""
    token = _current.set(profile)
    try:
        yield
    finally:
        _current.reset(token)


def exists(profile: str) -> bool:
    return profile in _known


def chosen(asked: str) -> str:
    """The profile a page asked for, if there is one by that id; main otherwise."""
    return asked if asked and exists(asked) else MAIN


def all_profiles() -> list[dict]:
    from server import database

    rows = database.query("SELECT id, name, color, can_edit FROM u.profiles ORDER BY id != ?, created, id", (MAIN,))
    return [{**r, "can_edit": bool(r["can_edit"])} for r in rows]


def _reload(c) -> None:
    global _known
    _known = {r[0] for r in c.execute("SELECT id FROM u.profiles")} | {MAIN}


def setup(c) -> None:
    """At every start: the profiles table, and once (u.user_version < 2) the data of before profiles made main's.
    In one transaction: stopped half way, the file is left as it was. Plays and listens get a profile column, likes
    are rebuilt with the profile in their key, tags remember who added them, plays point to their listen."""
    c.executescript(PROFILES_SCHEMA)
    c.create_function("wax_profile", 0, current)
    if c.execute("PRAGMA u.user_version").fetchone()[0] < VERSION:
        try:
            c.execute("BEGIN")
            _migrate(c)
            c.execute(f"PRAGMA u.user_version = {VERSION}")  # a constant, not input
            c.execute("COMMIT")
        except BaseException:
            c.execute("ROLLBACK")
            raise
    c.execute("INSERT OR IGNORE INTO u.profiles (id, name, can_edit, created) VALUES (?, 'Me', 1, ?)", (MAIN, time.time()))
    c.execute("UPDATE u.profiles SET can_edit = 1 WHERE id = ?", (MAIN,))
    c.commit()
    _reload(c)


def _columns(c, table: str) -> set[str]:
    return {r[1] for r in c.execute(f"PRAGMA u.table_info({table})")}  # a constant table name


def _migrate(c) -> None:
    # The defaults are for versions before profiles, which write rows without naming anyone: they go to main
    if "profile" not in _columns(c, "plays"):
        c.execute("ALTER TABLE u.plays ADD COLUMN profile TEXT NOT NULL DEFAULT 'main'")
    if "listen_id" not in _columns(c, "plays"):
        c.execute("ALTER TABLE u.plays ADD COLUMN listen_id INTEGER")  # the listen it counted (none before profiles)
    if "profile" not in _columns(c, "listens"):
        c.execute("ALTER TABLE u.listens ADD COLUMN profile TEXT NOT NULL DEFAULT 'main'")
    if "added_by" not in _columns(c, "album_tags"):
        c.execute("ALTER TABLE u.album_tags ADD COLUMN added_by TEXT NOT NULL DEFAULT 'main'")
    if "profile" not in _columns(c, "likes"):
        c.execute(
            "CREATE TABLE u.likes_new ("
            " profile TEXT NOT NULL DEFAULT 'main',"
            " kind    TEXT NOT NULL CHECK (kind IN ('album', 'track')),"
            " key     TEXT NOT NULL,"
            " created REAL NOT NULL,"
            " PRIMARY KEY (profile, kind, key))"
        )
        c.execute("INSERT INTO u.likes_new (profile, kind, key, created) SELECT 'main', kind, key, created FROM u.likes")
        c.execute("DROP TABLE u.likes")
        c.execute("ALTER TABLE u.likes_new RENAME TO likes")
    c.execute("CREATE INDEX IF NOT EXISTS u.listens_profile ON listens(profile, id)")
    c.execute("CREATE INDEX IF NOT EXISTS u.plays_profile ON plays(profile, played_at)")
