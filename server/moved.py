"""
wax-player: albums whose folder was renamed or moved
What the owner adds (likes, tags, plays, listens, covers, corrections, sets) is kept by album key and track path, both made
from the folder: a renamed folder would come back as a new album with none of it.
So a scan writes down what leaves the library (`gone_tracks`: size, length, title), and after each change looks for the same
files elsewhere: an album that is gone and one album that is there, every track the same, and no other that fits as well. The
owner's data then goes to it. The two can come in any order (copied first, deleted later) and days apart (KEEP_DAYS).
Files renamed inside their album: the same, track by track. When they are numbered anew they take each other's names (02 becomes 03,
03 becomes 04): `note` keeps what each file was before a scan reads it again (`read_tracks`), so the data goes with the music, not the name. Nothing
goes to a name before it is known what became of the file that had it: else two songs would share their likes for good.
Files are never read for this, nor touched. When two albums fit, nothing moves: the data stays under the old key.
These tables are in library.db: a library made again from nothing only forgets what went before.
"""

from __future__ import annotations

import time
from collections import defaultdict

from server import albumedits, albumsets, database, spelling, tracktitles, userdata

MOVED_SCHEMA = """
CREATE TABLE IF NOT EXISTS gone_tracks (
    path     TEXT PRIMARY KEY,
    home_key TEXT NOT NULL,          -- its album, as in tracks
    size     INTEGER NOT NULL,
    duration REAL NOT NULL,
    title    TEXT NOT NULL,
    disc_no  INTEGER NOT NULL,
    track_no INTEGER NOT NULL,
    gone_at  REAL NOT NULL
);
CREATE TABLE IF NOT EXISTS read_tracks (  -- what the files were that scans have read since `follow` last looked at them
    path     TEXT PRIMARY KEY,
    home_key TEXT NOT NULL,          -- '': a new file
    size     INTEGER NOT NULL DEFAULT 0,
    duration REAL NOT NULL DEFAULT 0,
    title    TEXT NOT NULL DEFAULT '',
    disc_no  INTEGER NOT NULL DEFAULT 0,
    track_no INTEGER NOT NULL DEFAULT 0,
    noted_at REAL NOT NULL
);
CREATE TABLE IF NOT EXISTS moved_albums (
    id          INTEGER PRIMARY KEY,
    new_key     TEXT NOT NULL,
    title       TEXT NOT NULL,
    artist      TEXT NOT NULL,
    from_folder TEXT NOT NULL,
    to_folder   TEXT NOT NULL,
    moved_at    REAL NOT NULL
);
"""

KEEP_DAYS = 90  # how long what went is remembered
NOTE_DAYS = 1  # what a scan noted and nobody looked at since
TOGETHER = 86400.0  # tracks of an album deleted longer than this before the last of it: taken out by the owner, not moved
FEW_TRACKS = 3  # an album of fewer tracks must have the same titles too: the size of one WAV file says little
SHOWN = 20  # the moves Settings > Tidy up can tell

ASIDE = "\x1f"  # in the name under which the data of a song is kept whose file is gone while another file has its name

_FIELDS = "path, home_key, size, duration, title, disc_no, track_no"
# what the owner gave an album: (table, column, extra condition). Constants, never input
_OWN = (
    ("plays", "album_key", ""),
    ("listens", "album_key", ""),
    ("likes", "key", " AND kind = 'album'"),
    ("album_tags", "album_key", ""),
    ("album_covers", "album_key", " AND auto = 0"),
    ("album_edits", "album_key", ""),
    ("album_set_discs", "disc_key", ""),
)


# The queues, the open pages and the address that a device plays from name a track by its id. So a track that is found again keeps the one it had.
# Nothing that knows an id outlives the server, but for a saved queue, which has the paths (database.track_ids_by_path).
_ids: dict[str, int] = {}  # path -> the id it had, of the tracks that left since the start
going: dict[int, str] = {}  # id -> path, of those that left in this scan and may be found again at its end: a queue saved now keeps them
_queued: frozenset = frozenset()  # ids that a queue holds: they stay
_newest = 0  # the last id given before this scan
renumbered = False  # the last `follow` gave a track its id back: what goes by the ids (the search index) is made again


def begin(again: bool = False) -> None:
    """A scan starts. A track that is there already has an id that somebody may use: only those that come now can take the one of a track that went.
    again: the scan before was not sure yet what went; those that came with it can too, but for what is in a queue since (`follow`)."""
    global _newest
    going.clear()
    if not again:
        _newest = database.query("SELECT COALESCE(MAX(id), 0) AS n FROM tracks")[0]["n"]


def _keep_ids(c, moves: dict[str, str]) -> None:
    global renumbered
    for old, new in moves.items():
        there = c.execute("SELECT id FROM tracks WHERE path = ?", (new,)).fetchone()
        if c.execute("SELECT 1 FROM tracks WHERE path = ?", (old,)).fetchone():
            continue  # another file has its name now, and with it the id; what is in _ids is of one that went before
        had = _ids.get(old)
        if not (had and there) or had == there["id"] or there["id"] <= _newest or there["id"] in _queued:
            continue
        if not c.execute("SELECT 1 FROM tracks WHERE id = ?", (had,)).fetchone():
            c.execute("UPDATE tracks SET id = ? WHERE id = ?", (had, there["id"]))
            renumbered = True


def remember(c, paths: list[str]) -> None:
    """Tracks about to leave the library. `c` is the library connection, inside the caller's lock."""
    now = time.time()
    for p in paths:
        if r := c.execute("SELECT id FROM tracks WHERE path = ?", (p,)).fetchone():
            _ids[p] = r["id"]
            going[r["id"]] = p
    c.executemany(
        f"INSERT OR REPLACE INTO gone_tracks ({_FIELDS}, gone_at) SELECT {_FIELDS}, ? FROM tracks WHERE path = ? AND home_key != ''",  # nosec B608
        [(now, p) for p in paths],
    )


def follow_places() -> None:
    """Before the albums are grouped: what is kept about a folder (a box set found online, "not a set") goes along when that folder has another
    name now. It is the one place where its files are, under the same names."""
    with database.lock():
        c = database.conn()
        gone = c.execute("SELECT path, size, duration, gone_at FROM gone_tracks").fetchall()
        if not gone:
            return
        there: dict[tuple, list[str]] | None = None
        folders: set[str] = set()

        def now_called(names: set[str]) -> dict[str, str]:
            nonlocal there
            if there is None:
                there = defaultdict(list)
                for t in c.execute("SELECT path, size, duration FROM tracks"):
                    there[_sound(t)].append(t["path"])
                    folder = _in(t["path"])
                    while folder not in folders:
                        folders.add(folder)
                        folder = _in(folder)
            return {f: new for f in names - folders if (new := place(f))}

        def place(folder: str) -> str:
            inside = [t for t in gone if t["path"].startswith(f"{folder}/")]
            last = max((t["gone_at"] for t in inside), default=0.0)
            inside = [t for t in inside if t["gone_at"] >= last - TOGETHER]  # others were replaced or deleted before
            found = []
            for t in inside:
                rest = t["path"][len(folder) :]
                if places := {p[: -len(rest)] for p in there.get(_sound(t), []) if p.endswith(rest)} - {""}:
                    found.append(places)
            one = set.intersection(*found) if len(found) * 2 > len(inside) else set()  # some may have been deleted before
            return one.pop() if len(one) == 1 else ""

        spelling.follow_boxes(c, now_called)
        for old, new in now_called({r["place"] for r in c.execute("SELECT place FROM u.set_refusals")}).items():
            c.execute("UPDATE OR IGNORE u.set_refusals SET place = ? WHERE place = ?", (new, old))
        c.commit()


def _sound(t) -> tuple:
    return t["size"], round(t["duration"], 2)


def _signature(tracks: list) -> tuple:
    return tuple(sorted((*_sound(t), t["title"] if len(tracks) < FEW_TRACKS else "") for t in tracks))


def _in_order(tracks: list) -> list:
    return sorted(tracks, key=lambda t: (*_sound(t), t["disc_no"], t["track_no"], t["title"], t["path"]))


def _by_album(rows) -> dict[str, list]:
    albums = defaultdict(list)
    for r in rows:
        albums[r["home_key"]].append(r)
    return albums


def _has_own(c, key: str, paths: list[str]) -> bool:
    """The owner added something to this album, or to one of its tracks."""
    # SQL is safe here: the names come from the constant above, values are bound parameters
    if any(c.execute(f"SELECT 1 FROM u.{table} /* every profile */ WHERE {col} = ?{also} LIMIT 1", (key,)).fetchone() for table, col, also in _OWN):  # nosec B608
        return True
    return any(
        c.execute("SELECT 1 FROM u.likes /* every profile */ WHERE kind = 'track' AND key = ?", (p,)).fetchone()
        or c.execute("SELECT 1 FROM u.playlist_tracks WHERE track_path = ?", (p,)).fetchone()
        or c.execute("SELECT 1 FROM u.track_edits WHERE track_path = ?", (p,)).fetchone()
        for p in paths
    )


def _follow_album(c, old: str, new: str, was: list, now: list) -> None:
    """All of the owner's data about an album, to the same album in its new place. What the new place has of its own wins,
    but for what wax-player found by itself."""
    moves = {a["path"]: b["path"] for a, b in zip(_in_order(was), _in_order(now), strict=True)}
    _keep_ids(c, moves)
    userdata.move_tracks(c, moves)
    c.execute("DELETE FROM u.album_info WHERE album_key = ? AND status != 'found'", (new,))
    c.execute("DELETE FROM u.album_discogs WHERE album_key = ? AND kind = ''", (new,))
    c.execute("DELETE FROM u.album_labels WHERE album_key = ? AND labels = '[]'", (new,))
    c.execute("UPDATE OR IGNORE u.album_loudness SET album_key = ? WHERE album_key = ?", (new, old))  # the same sound: not measured again
    albumedits.follow(c, {old: {new}}, set())
    albumsets.follow(c, {old: {new}}, set())
    userdata.move_album_keys(c, {old: {new}}, same_album=True)


def note(paths: list[str]) -> None:
    """Files that a scan is about to read, new ones too: what the library knows of them, until `follow` has looked. What is noted already stays: a
    scan was stopped before that, or waits for the rest of the folder."""
    with database.lock():
        c, now = database.conn(), time.time()
        if c.execute("SELECT 1 FROM read_tracks WHERE noted_at < ? LIMIT 1", (now - NOTE_DAYS * 86400,)).fetchone():
            c.execute("DELETE FROM read_tracks")  # an older version scanned since: too much may have happened to say what went where
        c.executemany(
            f"INSERT OR IGNORE INTO read_tracks ({_FIELDS}, noted_at) SELECT {_FIELDS}, ? FROM tracks WHERE path = ?",  # nosec B608 - a constant
            [(now, p) for p in paths],
        )
        c.executemany("INSERT OR IGNORE INTO read_tracks (path, home_key, noted_at) VALUES (?, '', ?)", [(p, now) for p in paths])
        c.commit()


def noted(waiting: set[str] | frozenset = frozenset()) -> bool:
    """Is there something for `follow` to look at? A scan was stopped, or a folder that waited is all read now."""
    return any(_in(r["path"]) not in waiting for r in database.query("SELECT path FROM read_tracks"))


def _in(path: str) -> str:
    return path.rpartition("/")[0] or "."


def follow(waiting: set[str] | frozenset = frozenset(), queued: set[int] | frozenset = frozenset()) -> set[str]:
    """After the albums are grouped: the owner's data follows what moved. Returns the folders of the albums it went to; the
    caller groups the albums again when there are any (a correction or a set may be among it).
    `queued`: the ids that the queues hold now.
    `waiting`: folders with files that are still being written. Their files are looked at when all of them are read."""
    global renumbered, _queued
    _queued = frozenset(queued)
    with database.lock():
        c, renumbered = database.conn(), False
        folders = _follow(c, waiting)
        numbers = albumsets.renumbered(c) | tracktitles.behind()
        c.commit()  # after an error the lock takes all of it back: what was noted is still there for the next scan
        going.clear()
    if folders:
        print(f"  moved folders: what you added follows, in {len(folders)} folder{'s' if len(folders) > 1 else ''}")
    return folders | numbers


def _follow(c, waiting) -> set[str]:
    c.execute("DELETE FROM gone_tracks WHERE gone_at < ? AND instr(path, ?) = 0", (time.time() - KEEP_DAYS * 86400, ASIDE))
    read = [t for t in c.execute(f"SELECT {_FIELDS}, noted_at AS since FROM read_tracks").fetchall() if _in(t["path"]) not in waiting]  # nosec B608 - a constant
    if not read and not c.execute("SELECT 1 FROM gone_tracks LIMIT 1").fetchone():
        return set()
    now_there = {t["path"]: t for t in c.execute(f"SELECT {_FIELDS} FROM tracks WHERE home_key != ''")}  # nosec B608 - a constant
    # read, and taken away before anybody looked: what it was before is what counts
    c.executemany(
        f"INSERT OR REPLACE INTO gone_tracks ({_FIELDS}, gone_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",  # nosec B608 - a constant
        [(*tuple(t)[:7], t["since"]) for t in read if t["home_key"] and t["path"] not in now_there],
    )
    gone = c.execute(f"SELECT {_FIELDS}, gone_at AS since FROM gone_tracks").fetchall()  # nosec B608 - a constant
    _follow_renamed(c, [t for t in gone if _in(t["path"]) not in waiting], read, now_there)
    c.executemany("DELETE FROM read_tracks WHERE path = ?", [(t["path"],) for t in read])
    c.executemany("DELETE FROM gone_tracks WHERE path = ?", [(t["path"],) for t in gone if t["path"] in now_there and _in(t["path"]) not in waiting])
    return _follow_albums(c, _by_album(now_there.values()))


def _follow_albums(c, here: dict[str, list]) -> set[str]:
    """Whole albums that are gone, and the one album that has the same files."""
    folders: set[str] = set()
    lost, found = defaultdict(list), defaultdict(list)
    for key, tracks in _by_album(c.execute(f"SELECT {_FIELDS}, gone_at FROM gone_tracks WHERE instr(path, ?) = 0", (ASIDE,)).fetchall()).items():  # nosec B608
        if key in here:
            continue
        last = max(t["gone_at"] for t in tracks)
        tracks = [t for t in tracks if t["gone_at"] >= last - TOGETHER]
        lost[_signature(tracks)].append((key, tracks))
    if lost:
        for key, tracks in here.items():
            found[_signature(tracks)].append((key, tracks))
    for signature, olds in lost.items():
        news = found.get(signature, [])
        if len(olds) != 1 or len(news) != 1:
            continue
        (old, was), (new, now) = olds[0], news[0]
        told = _has_own(c, old, [t["path"] for t in was])
        _follow_album(c, old, new, was, now)  # its loudness and what was found online too: nothing to do again
        if told:
            folders |= {_in(t["path"]) for t in now}
            _note(c, new, was, now)
        c.execute("DELETE FROM gone_tracks WHERE home_key = ? AND instr(path, ?) = 0", (old, ASIDE))
        c.execute("UPDATE gone_tracks SET home_key = ? WHERE home_key = ?", (new, old))  # a song missing from it may still come back
    return folders


def _same_file(a, b) -> bool:
    return a["home_key"] == b["home_key"] and _sound(a) == _sound(b) and a["title"] == b["title"]


def _in_place(t) -> tuple:
    return (t["path"], round(t["duration"], 2))


# how a file is known again in its album, the surest first: the same file, its title written anew, its tags written anew where it was, or elsewhere
_ALIKE = (
    lambda t: (t["home_key"], *_sound(t), t["title"]),
    lambda t: (t["home_key"], *_sound(t)),
    _in_place,
    lambda t: (t["home_key"], round(t["duration"], 2), t["title"]),
)
# too little to follow a file by, enough to say that a song may still be there: a better copy of it, one of several copies, one that is in another
# album now, in the same folder
_MAYBE = tuple(
    alike
    for where in (lambda t: t["home_key"], lambda t: _in(t["path"]))
    for alike in (
        lambda t, where=where: (0, where(t), *_sound(t)),
        lambda t, where=where: (1, where(t), t["title"]),
    )
)


def _follow_renamed(c, gone: list, read: list, now: dict) -> None:
    """Files renamed inside their album: what the owner gave each goes to its new name. `gone`: what left the library, `read`: what the files were
    that were read since, `now`: the library, by path."""
    fresh = {t["path"] for t in read}  # with another content than before
    was = {}
    for t in (*gone, *read):
        there = now.get(t["path"])
        if t["home_key"] and there is not None and _same_file(t, there):
            fresh.discard(t["path"])
        elif t["home_key"] and (there is None or t["path"] in fresh):
            was[t["path"]] = t
    if not was:
        return
    keys = {t["home_key"] for t in was.values()}
    left, free = dict(was), {p: t for p, t in now.items() if t["home_key"] in keys}
    pairs: dict[str, str] = {}
    for alike in _ALIKE:
        lost, found = defaultdict(list), defaultdict(list)
        for tracks, by in ((left, lost), (free, found)):
            for p, t in tracks.items():
                by[alike(t)].append(p)
        for what, olds in lost.items():
            news = found.get(what, [])
            if len(olds) != 1:
                continue
            old = olds[0]
            new = [p for p in news if p in fresh]
            if len(new) != 1:
                if len(news) != 1 or old in now:  # a copy that was there all the time takes only what a deleted file had
                    continue
                new = news
            pairs[old] = new[0]
            del left[old], free[new[0]]

    # an album with a song that may still be somewhere, nobody can say where: nothing of it is moved but what was moved before there were notes. The
    # same for an album whose names one of its moves would need, and for one that is done (see _done)
    found_again = set(pairs.values())
    rest = {f(now[p]) for p in fresh if p in now and p not in found_again for f in _MAYBE}
    done = _done(c, was)
    held = done | {t["home_key"] for p, t in left.items() if p in now and any(f(t) in rest for f in _MAYBE)}
    more = held
    while more:
        names = {p for p, t in was.items() if p in now and t["home_key"] in held}
        more = {was[old]["home_key"] for old, new in pairs.items() if old != new and new in names} - held
        held = held | more
    pairs = {old: new for old, new in pairs.items() if was[old]["home_key"] not in held} | _only_gone(was, now, held - done)

    at = time.time()
    aside = {p for p in left if p in now and left[p]["home_key"] not in held} & {new for old, new in pairs.items() if old != new}
    for p in aside:  # its file is gone, and its name went to another song
        name = f"{p}{ASIDE}{at:.6f}"
        userdata.move_tracks(c, {p: name})
        _keep(c, name, left[p], at)
    _keep_ids(c, pairs)
    userdata.move_tracks(c, pairs)
    c.executemany("DELETE FROM gone_tracks WHERE path = ?", [(p,) for p in pairs])


def _keep(c, name: str, t, at: float) -> None:
    c.execute(
        f"INSERT OR REPLACE INTO gone_tracks ({_FIELDS}, gone_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",  # nosec B608 - a constant
        (name, *tuple(t)[1:7], at),
    )


def _only_gone(was: dict, now: dict, albums: set[str]) -> dict[str, str]:
    """In these albums: files whose name is gone, each to the one track of the same sound."""
    lost, found = defaultdict(list), defaultdict(list)
    for p, t in was.items():
        if p not in now and t["home_key"] in albums:
            lost[t["home_key"], _sound(t)].append(p)
    for p, t in now.items():
        if t["home_key"] in albums:
            found[t["home_key"], _sound(t)].append(p)
    return {olds[0]: found[s][0] for s, olds in lost.items() if len(olds) == 1 and len(found.get(s, [])) == 1}


def _done(c, was: dict) -> set[str]:
    """Albums whose tracks have their new names in the owner's data already, though this library does not know: the two are two files, and one can be
    of a moment before the other (the power went, a backup was put back). Moved again, everything would go one song too far."""
    albums, now_is = set(), time.time()  # a move from later than now was made while the clock was wrong: it says nothing
    for p, t in was.items():
        for r in c.execute("SELECT new, at FROM u.old_names WHERE kind = 'track' AND old = ? AND at BETWEEN ? AND ?", (p, t["since"], now_is)).fetchall():
            albums.add(t["home_key"])
            if ASIDE in r["new"]:
                _keep(c, r["new"], t, r["at"])
            c.execute("DELETE FROM gone_tracks WHERE path = ?", (p,))
    return albums


def _folder(tracks: list) -> str:
    """The folder that holds all the tracks (the album's, over its disc folders)."""
    parts = [t["path"].split("/")[:-1] for t in tracks]
    common = []
    for level in zip(*parts, strict=False):
        if len(set(level)) > 1:
            break
        common.append(level[0])
    return "/".join(common)


def _note(c, new: str, was: list, now: list) -> None:
    title, artist = c.execute(
        "SELECT COALESCE(edit_album, album), COALESCE(edit_album_artist, NULLIF(album_artist, ''), artist) FROM tracks WHERE path = ?", (now[0]["path"],)
    ).fetchone()
    c.execute(
        "INSERT INTO moved_albums (new_key, title, artist, from_folder, to_folder, moved_at) VALUES (?, ?, ?, ?, ?, ?)",
        (new, title, artist, _folder(was), _folder(now), time.time()),
    )
    c.execute("DELETE FROM moved_albums WHERE id <= (SELECT MAX(id) FROM moved_albums) - ?", (SHOWN,))


def listing() -> dict:
    """The latest albums recognised in another folder, for Settings > Tidy up; newest first."""
    return {
        "albums": database.query(
            "SELECT a.id AS album_id, m.title, m.artist, m.from_folder, m.to_folder, m.moved_at"
            " FROM moved_albums m LEFT JOIN albums a ON a.key = m.new_key ORDER BY m.id DESC"
        )
    }
