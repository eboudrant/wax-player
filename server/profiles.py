"""
wax-player: profiles, the people who listen (one library, each with their own likes, history and plays)
The first profile is "main": everything recorded before profiles is its own. Other ids are random and never reused,
since browsers remember them. Tags stay shared, each remembers who added it (u.album_tags.added_by).

A request is about the profile its page sends (header X-Wax-Profile, or ?profile=); without one, or with one that does
not exist, it is main. The handler sets it for the request (`use`), and SQL reads it with wax_profile(), a function of the
connection: every query on u.likes, u.plays or u.listens names the profile (tests/test_profiles.py checks it); one meant
for every profile says so in an SQL comment, /* every profile */. Code running outside a request (the player recording
what plays) passes the profile itself: a queue entry knows who put it there (player.Entry.by).

A profile has a name and a colour (COLORS, drawn as a round letter: static/wax-design/tokens.css --wx-person-*); anyone can make one, up
to MOST, and change its name. Only one that has nothing yet, no like, no listen and no playlist, can be removed, so nothing recorded is ever lost here.
Incognito, the theme, the meters' look and the cover's colours are each profile's too, in settings.json: main's stay where versions before profiles read them,
the others' are in a dict by profile (`setting`, `keep`).

Not a lock: anyone who can open wax-player can choose any profile. What only an admin may change, once there is a PIN, is in server/admins.py.
"""

from __future__ import annotations

import contextlib
import contextvars
import secrets
import threading
import time

MAIN = "main"
VERSION = 2  # u.user_version once this migration ran (1: the history's copy of old plays, server/history.py)

PROFILES_SCHEMA = """
CREATE TABLE IF NOT EXISTS u.profiles (
    id       TEXT PRIMARY KEY,
    name     TEXT NOT NULL,
    color    TEXT NOT NULL DEFAULT '',
    can_edit INTEGER NOT NULL DEFAULT 0,  -- an admin (server/admins.py); the first profile is one at first, and there always is one
    created  REAL NOT NULL,
    place    INTEGER NOT NULL DEFAULT 0  -- in the order that an admin gave them, from 1; 0: none yet, behind those that have one
);
"""

_current: contextvars.ContextVar[str] = contextvars.ContextVar("wax_profile", default=MAIN)
_known: set[str] = {MAIN}
_admins: set[str] = {MAIN}
_writing = threading.Lock()  # one change of the profiles at a time
changes = 0  # of who there is, their names, colours and who is an admin, since the start (server/news.py)

COLORS = ("sand", "sky", "leaf", "rose", "lilac", "coral", "mint", "straw")  # the names of tokens; the first free one is offered
MOST = 12
NAME_LENGTH = 30


class ProfileError(ValueError):
    def __init__(self, message: str, status: int = 400):
        super().__init__(message)
        self.status = status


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


def is_admin(profile: str) -> bool:
    return profile in _admins


def chosen(asked: str) -> str:
    """The profile a page asked for, if there is one by that id; main otherwise."""
    return asked if asked and exists(asked) else MAIN


def all_profiles() -> list[dict]:
    """The first one first, then by the day they were made, whatever order an admin gave them: clients in use take the first of the list for `MAIN`."""
    from server import database

    rows = database.query("SELECT id, name, color, can_edit, place FROM u.profiles ORDER BY id != ?, created, id", (MAIN,))
    return [{**r, "can_edit": bool(r["can_edit"]), "color": r["color"] if r["color"] in COLORS else COLORS[i % len(COLORS)]} for i, r in enumerate(rows)]


def public() -> list[dict]:
    """The profiles as the pages and clients see them, the first one first: id, name, colour, whether an admin (of use once there is a PIN), and
    the place on the screen (from 1; 0: none, behind those that have one)."""
    return [{"id": p["id"], "name": p["name"], "color": p["color"], "admin": p["can_edit"], "place": p["place"]} for p in all_profiles()]


def answer() -> dict:
    """GET /api/profiles: who there is, who this request is about, the colours, and those that can be removed."""
    listed = public()
    return {
        "profiles": [{**p, "empty": p["id"] != MAIN and not _has_data(p["id"])} for p in listed],
        "profile": chosen(current()),
        "colors": list(COLORS),
        "most": MOST,
    }


def _name(asked, but: str = "") -> str:
    """A name as it is kept: one line, not too long, nobody else's."""
    if not isinstance(asked, str):
        raise ProfileError("a profile needs a name")
    name = " ".join("".join(ch if ch.isprintable() else " " for ch in asked).split())
    if not name:
        raise ProfileError("a profile needs a name")
    if len(name) > NAME_LENGTH:
        raise ProfileError(f"a name has {NAME_LENGTH} characters at most")
    if any(p["name"].casefold() == name.casefold() for p in all_profiles() if p["id"] != but):
        raise ProfileError(f"there is already a profile named {name}", 409)
    return name


def _color(asked) -> str:
    if asked not in COLORS:
        raise ProfileError(f"color must be one of {', '.join(COLORS)}")
    return asked


def _admin(asked) -> bool:
    if not isinstance(asked, bool):
        raise ProfileError("admin is true or false")
    return asked


def add(name, color=None, admin=False) -> str:
    """A new profile, with nothing in it yet; its id."""
    from server import database

    with _writing:
        listed = public()
        if len(listed) >= MOST:
            raise ProfileError(f"there can be {MOST} profiles at most", 409)
        name = _name(name)
        taken = {p["color"] for p in listed}
        admin = _admin(admin)
        color = _color(color) if color else next((c for c in COLORS if c not in taken), COLORS[len(listed) % len(COLORS)])
        new = secrets.token_hex(8)
        with database.lock():
            c = database.conn()
            c.execute("INSERT INTO u.profiles (id, name, color, can_edit, created) VALUES (?, ?, ?, ?, ?)", (new, name, color, admin, time.time()))
            c.commit()
            _known.add(new)
            if admin:
                _admins.add(new)
        _changed()
        return new


def _changed() -> None:
    global changes
    changes += 1


def change(profile: str, body: dict) -> None:
    """Another name, another colour, an admin or not. Its likes and listens do not know the name: nothing moves."""
    from server import database

    with _writing:
        if not exists(profile):
            raise ProfileError("no such profile", 404)
        new = {}
        if "name" in body:
            new["name"] = _name(body["name"], but=profile)
        if "color" in body:
            new["color"] = _color(body["color"])
        if "admin" in body:
            new["can_edit"] = _admin(body["admin"])
            if not body["admin"]:
                _another_admin(profile)
        with database.lock():
            c = database.conn()
            for column, value in new.items():
                c.execute(f"UPDATE u.profiles SET {column} = ? WHERE id = ?", (value, profile))  # nosec B608 - one of the three columns above
            c.commit()
            if "can_edit" in new:
                (_admins.add if new["can_edit"] else _admins.discard)(profile)
        _changed()


def order(ids) -> None:
    """All of them in another order: on the screen only (`place`). The list stays as it is, and who `MAIN` is too."""
    from server import database

    if not isinstance(ids, list) or not all(isinstance(i, str) for i in ids):
        raise ProfileError("ids is the list of all the profiles")
    with _writing:
        places = {p["id"]: p["place"] for p in all_profiles()}
        if sorted(ids) != sorted(places):
            raise ProfileError("the profiles are others by now: look again", 409)
        if list(places.values()) == [ids.index(i) + 1 for i in places]:
            return
        with database.lock():
            c = database.conn()
            c.executemany("UPDATE u.profiles SET place = ? WHERE id = ?", [(n, i) for n, i in enumerate(ids, 1)])
            c.commit()
        _changed()


def _another_admin(profile: str) -> None:
    """Without an admin nobody could change the settings, once there is a PIN."""
    if _admins == {profile}:
        raise ProfileError("one admin has to stay: make somebody else one first", 409)


def _has_data(profile: str) -> bool:
    from server import database

    return any(
        database.query(f"SELECT 1 FROM u.{table} WHERE profile = ? LIMIT 1", (profile,))  # nosec B608 - a constant table name
        for table in ("likes", "plays", "listens", "playlists", "podcast_follows", "podcast_places", "podcast_likes")
    ) or bool(database.query("SELECT 1 FROM u.podcast_marks WHERE profile = ? AND episode > 0 LIMIT 1", (profile,)))


def remove(profile: str) -> None:
    """A profile made by mistake: only while it has no like, no listen, no podcast and no playlist, not even a deleted one. Its id is never used again."""
    from server import database, renderers

    with _writing:
        if not exists(profile):
            raise ProfileError("no such profile", 404)
        if profile == MAIN:
            raise ProfileError("the first profile stays: it can have another name", 409)
        _another_admin(profile)
        with database.lock():
            if _has_data(profile):
                raise ProfileError("this profile has likes, listens, playlists or podcasts: it stays", 409)
            c = database.conn()
            c.execute("DELETE FROM u.profiles WHERE id = ?", (profile,))
            c.execute("DELETE FROM u.last_changes WHERE profile = ?", (profile,))  # of likes it took back
            c.execute("DELETE FROM u.podcast_marks WHERE profile = ?", (profile,))  # what it took away
            c.commit()
            _admins.discard(profile)
            _known.discard(profile)  # from here what its pages and its queue play is the first profile's (`chosen`)
        _changed()
        with _settings:  # as in `keep`: what somebody else chooses at this moment must not be lost
            saved = renderers.load_settings()
            renderers.save_settings(**{k: {p: v for p, v in saved[k].items() if p != profile} for k in PERSONAL.values() if isinstance(saved.get(k), dict)})


# ── the settings of each profile (data/settings.json) ──

PERSONAL = {  # main's key, the others'
    "incognito": "incognito_profiles",
    "theme": "theme_profiles",
    "meter_look": "meter_look_profiles",
    "cover_colors": "cover_colors_profiles",
}


def setting(key: str, profile: str):
    """What this profile chose, None when nothing."""
    from server import renderers

    saved = renderers.load_settings()
    if profile == MAIN:
        return saved.get(key)
    others = saved.get(PERSONAL[key])
    return others.get(profile) if isinstance(others, dict) else None


def keep(key: str, value, profile: str) -> None:
    from server import renderers

    if profile == MAIN:
        renderers.save_settings(**{key: value})
        return
    with _settings:  # read, then written: two people choosing at once must not lose one
        others = renderers.load_settings().get(PERSONAL[key])
        renderers.save_settings(**{PERSONAL[key]: {**(others if isinstance(others, dict) else {}), profile: value}})


_settings = threading.Lock()


def _reload(c) -> None:
    global _known, _admins
    _known = {r[0] for r in c.execute("SELECT id FROM u.profiles")} | {MAIN}
    _admins = {r[0] for r in c.execute("SELECT id FROM u.profiles WHERE can_edit")}


def setup(c) -> None:
    """At every start: the profiles table, and once (u.user_version < 2) the data of before profiles made main's.
    In one transaction: stopped half way, the file is left as it was. Plays and listens get a profile column, likes
    are rebuilt with the profile in their key, tags remember who added them, plays point to their listen."""
    c.executescript(PROFILES_SCHEMA)
    if "place" not in _columns(c, "profiles"):
        c.execute("ALTER TABLE u.profiles ADD COLUMN place INTEGER NOT NULL DEFAULT 0")  # versions before it read and write the others as ever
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
    c.execute("UPDATE u.profiles SET can_edit = 1 WHERE id = ? AND NOT EXISTS (SELECT 1 FROM u.profiles WHERE can_edit)", (MAIN,))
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
