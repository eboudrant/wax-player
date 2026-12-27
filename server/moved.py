"""
wax-player: albums whose folder was renamed or moved
What the owner adds (likes, tags, plays, listens, covers, corrections, sets) is kept by album key and track path, both made
from the folder: a renamed folder would come back as a new album with none of it.
So a scan writes down what leaves the library (`gone_tracks`: size, length, title), and after each change looks for the same
files elsewhere: an album that is gone and one album that is there, every track the same, and no other that fits as well. The
owner's data then goes to it. The two can come in any order (copied first, deleted later) and days apart (KEEP_DAYS).
Files renamed inside their album: the same, track by track. When they are numbered anew they take each other's names (02 becomes 03,
03 becomes 04): the scan hands over what the files with those names were before (`before`), so the data goes with the music, not the name.
Files are never read for this, nor touched. When two albums fit, nothing moves: the data stays under the old key.
Both tables are in library.db: a library made again from nothing only forgets what went before.
"""

from __future__ import annotations

import time
from collections import defaultdict

from server import albumedits, albumsets, database, userdata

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
TOGETHER = 86400.0  # tracks of an album deleted longer than this before the last of it: taken out by the owner, not moved
FEW_TRACKS = 3  # an album of fewer tracks must have the same titles too: the size of one WAV file says little
SHOWN = 20  # the moves Settings > Tidy up can tell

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


def remember(c, paths: list[str]) -> None:
    """Tracks about to leave the library. `c` is the library connection, inside the caller's lock."""
    now = time.time()
    c.executemany(
        f"INSERT OR REPLACE INTO gone_tracks ({_FIELDS}, gone_at) SELECT {_FIELDS}, ? FROM tracks WHERE path = ? AND home_key != ''",  # nosec B608
        [(now, p) for p in paths],
    )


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
        for p in paths
    )


def _follow_album(c, old: str, new: str, was: list, now: list) -> None:
    """All of the owner's data about an album, to the same album in its new place. What the new place has of its own wins,
    but for what wax-player found by itself."""
    userdata.move_tracks(c, {a["path"]: b["path"] for a, b in zip(_in_order(was), _in_order(now), strict=True)})
    if c.execute("SELECT 1 FROM u.album_covers WHERE album_key = ? AND auto = 0 AND digest != ''", (old,)).fetchone():
        c.execute("DELETE FROM u.album_covers WHERE album_key = ? AND auto = 1", (new,))
    c.execute("DELETE FROM u.album_info WHERE album_key = ? AND status != 'found'", (new,))
    c.execute("DELETE FROM u.album_discogs WHERE album_key = ? AND kind = ''", (new,))
    c.execute("UPDATE OR IGNORE u.album_loudness SET album_key = ? WHERE album_key = ?", (new, old))  # the same sound: not measured again
    albumedits.follow(c, {old: {new}}, set())
    albumsets.follow(c, {old: {new}}, set())
    userdata.move_album_keys(c, {old: {new}})


def before(paths: list[str]) -> dict[str, dict]:
    """What the library knows of these files, before a scan reads them again."""
    return {
        r["path"]: r
        for i in range(0, len(paths), 500)
        for r in database.query(
            f"SELECT {_FIELDS} FROM tracks WHERE home_key != '' AND path IN ({','.join('?' * len(paths[i : i + 500]))})",  # nosec B608 - a constant
            tuple(paths[i : i + 500]),
        )
    }


def follow(read: dict[str, dict] | None = None, changed: list[str] | tuple = ()) -> set[str]:
    """After the albums are grouped: the owner's data follows what moved. Returns the folders of the albums it went to; the
    caller groups the albums again when there are any (a correction or a set may be among it).
    `changed`: the files this scan has read, `read`: what they were (`before`)."""
    with database.lock():
        c = database.conn()
        c.execute("DELETE FROM gone_tracks WHERE path IN (SELECT path FROM tracks) OR gone_at < ?", (time.time() - KEEP_DAYS * 86400,))
        gone = _by_album(c.execute(f"SELECT {_FIELDS}, gone_at FROM gone_tracks").fetchall())  # nosec B608 - a constant
        if not gone and not read:
            c.commit()
            return set()
        here = _by_album(c.execute(f"SELECT {_FIELDS} FROM tracks WHERE home_key != ''").fetchall())  # nosec B608 - a constant
        folders: set[str] = set()

        now_there = {t["path"]: t for tracks in here.values() for t in tracks} if read else {}
        other = _by_album(
            t for p, t in (read or {}).items() if p in now_there and now_there[p]["home_key"] == t["home_key"] and _sound(now_there[p]) != _sound(t)
        )
        for key in here.keys() & (gone.keys() | other.keys()):
            _follow_renamed(c, gone.get(key, []), other.get(key, []), here[key], set(changed))
        lost, found = defaultdict(list), defaultdict(list)
        for key, tracks in gone.items():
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
                folders |= {t["path"].rpartition("/")[0] or "." for t in now}
                _note(c, new, was, now)
            c.execute("DELETE FROM gone_tracks WHERE home_key = ?", (old,))
        c.commit()
    if folders:
        print(f"  moved folders: what you added follows, in {len(folders)} folder{'s' if len(folders) > 1 else ''}")
    return folders


def _follow_renamed(c, gone: list, other: list, now: list, changed: set[str]) -> None:
    """Files renamed inside their album: each to the one track of the same sound, or, when its tags were written too, of the same length and title.
    `gone`: their names are no longer there. `other`: another file has their name now."""
    left, free = {t["path"]: t for t in (*gone, *other)}, {t["path"]: t for t in now}
    names = {t["path"] for t in other}
    pairs: dict[str, str] = {}
    for alike, only_new in ((lambda t: (*_sound(t), t["title"]), False), (_sound, False), (lambda t: (round(t["duration"], 2), t["title"]), True)):
        lost, found = defaultdict(list), defaultdict(list)
        for tracks, by in ((left, lost), (free, found)):
            for p, t in tracks.items():
                by[alike(t)].append(p)
        for what, olds in lost.items():
            news = found.get(what, [])
            # a copy that was there all the time takes only what a deleted file had
            if len(olds) == len(news) == 1 and (news[0] in changed or not (only_new or olds[0] in names)):
                pairs[olds[0]] = news[0]
                del left[olds[0]], free[news[0]]
    now_at = time.time()
    for p in names & left.keys() & {new for old, new in pairs.items() if old != new}:  # its file is gone, and its name went to another one that was here
        aside, t = f"{p}\x1f{now_at:.6f}", left[p]
        userdata.set_track_aside(c, p, aside)
        c.execute(
            f"INSERT OR REPLACE INTO gone_tracks ({_FIELDS}, gone_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",  # nosec B608 - a constant
            (aside, *(t[f] for f in _FIELDS.split(", ")[1:]), now_at),
        )
    userdata.move_tracks(c, pairs)
    c.executemany("DELETE FROM gone_tracks WHERE path = ?", [(p,) for p in pairs])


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
