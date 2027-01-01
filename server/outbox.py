"""
wax-player: what a client tells later (POST /api/outbox)
A client may play, like and tag while the server cannot be reached. It writes each thing down as a line with an id of its own,
and sends the lines when the server answers again. Each line counts once, however often it is sent: its id is written
together with what it changes (u.outbox_seen, in user.db, so a backup always holds the ids of exactly what it holds).

The request: {"server", "now", "before", "lines": [...]}, up to 100 lines and 64 KB, the oldest line first (over several requests
too: a line whose time cannot be right is put next to the others of its request). `server` is the one of /api/hello that the
lines are for, `now` the client's clock as it sends them (seconds since 1970, as every time here). Refused whole: 400, not this shape; 413, too
large; 409, for another server. The answer: {"now", "again", "lines": [{"id", "is", "why"?, "now_at"?}]}.

A line is a listen, a like, a tag, a place in an episode or a mark in one. It names tracks and albums by path and album key, never by number
(an episode has nothing else):
  {"id", "what": "listen", "at", "profile", "track", "album"?, "from"?, "ended", "position", "heard", "outcome", "device"?, "title"?, "artist"?,
   "album_title"?, "duration"?}: `at`, when the sound began, at the second `from`; `ended`, when it stopped, at `position`; `heard`: seconds of sound.
   The texts are for a track that is no longer in the library. Only for music of the client's own queue: what plays through
   /api/browser/sync is counted already
  {"id", "what": "like", "at", "profile", "kind": "album"|"track", "key", "on"}
  {"id", "what": "like", "at", "profile", "kind": "episode", "podcast", "episode", "title", "published", "on"}: an episode, named as in the line "episode"
   below. Only for a server whose /api/hello can "episode_likes"
  {"id", "what": "tag", "at", "profile", "album", "tag", "on"}
  {"id", "what": "episode", "at", "profile", "podcast", "episode", "title", "published", "position", "played"}: how far somebody got in an episode, or
   what they said of it by hand (played; or not played, position 0), at the second `at`. An episode has no name but its number, and a server that went back
   to a backup may give that one to another: its podcast, and its title or its date, have to be as the server said them. Not for what was
   heard in private. Only for a server whose /api/hello can "episode_lines": while podcasts are switched off, the client keeps them
  {"id", "what": "bookmark", "at", "profile", "mark", "podcast", "episode", "title", "published", "position", "color"?, "comment"?}, or with "mark"
   and "gone": true and nothing else about it: a mark in an episode (server/podcastmarks.py), `mark` its id. Each names the whole place: they may come in any
   order. Only for a server whose /api/hello can "bookmarks"
The answer says for each line, in the same order: taken, known (this id was here already), older (something later was said about it:
nothing to change), or refused with `why`: profile (it is gone: never given to another), full (all the tags or marks there can be),
unknown (a newer client's line), episode (it is not there, or this profile does not follow its podcast), off (podcasts are switched off: keep it),
line (it makes no sense). A refused line leaves no trace. "now_at": the name it goes by now;
an album that is a disc of a set now goes by the set's.

`before` is the last line the client had an answer for that was not refused. A server that does not know it went back to a backup
and says "again": true, and the client sends what it kept.
"""

from __future__ import annotations

import contextlib
import math
import re
import sqlite3
import time
from functools import partial

from server import albumsets, database, episodeahead, episodewave, history, podcastmarks, podcasts, profiles, spelling, userdata

OUTBOX_SCHEMA = """
CREATE TABLE IF NOT EXISTS u.outbox_seen (
    id      TEXT PRIMARY KEY,
    seen_at REAL NOT NULL
) WITHOUT ROWID;
"""

MOST = 100  # lines in one request
ID_RE = re.compile(r"[A-Za-z0-9_-]{16,64}")
CLOCK_OFF = 5.0  # seconds a client's clock may differ before its times are corrected
FIRST = 1796083200.0  # 1 December 2026, before there was any of this: an earlier date is a clock that was never set
JUST_BEFORE = 0.0001  # seconds, between lines whose times cannot be right: they keep their order
LONGEST = 86400.0  # seconds of one listen
PAUSES = 4 * 3600.0  # the pauses of one listen, at most: longer, and the clock was set right during it
STRETCH = 120.0  # seconds between two places of an episode that plays, at most; and how long ago the last one may be
FASTEST = 3.0  # times as fast as it was spoken
NAME = 4096
TEXT = 500


class OutboxError(ValueError):
    def __init__(self, message: str, status: int = 400):
        super().__init__(message)
        self.status = status


class _Refused(Exception):
    pass


def take(body: dict, only: str = "") -> dict:
    """The answer to a client that sends its lines. `only`: the one profile they may be of, for who signed in from outside."""
    lines, before, server = body.get("lines"), body.get("before"), body.get("server")
    sent = _number(body.get("now"))
    if not isinstance(lines, list) or sent is None or not isinstance(server, str) or not (before is None or isinstance(before, str)):
        raise OutboxError("send server, now, before and lines")
    if len(lines) > MOST:
        raise OutboxError(f"{MOST} lines at most", 413)
    if server != database.server_id():
        raise OutboxError("these lines are for another server", 409)
    now = time.time()
    off = now - sent
    batch = _Batch(now, off if abs(off) > CLOCK_OFF else 0.0)
    with database.lock():
        c = database.conn()
        try:
            again = before is not None and not _seen(c, before)
            answers = [batch.line(c, line, at, only) for line, at in zip(lines, batch.times(lines), strict=True)]
            c.commit()
        except BaseException:
            c.rollback()
            raise
        for said in batch.said:
            userdata.say(c, *said)
    if batch.listens:
        history.prune()
    if not only:
        _outlines(batch.places, now)
    return {"now": now, "again": again, "lines": answers}


# The episodes that clients play by themselves: (who, the episode) -> where and when this stretch of playing began, and where and when it was last.
# The server sees only the places it is told, now and then, while one plays.
_plays: dict[tuple[str, int], tuple[float, float, float, float]] = {}


def _outlines(places: list[tuple[str, int, float, float]], now: float) -> None:
    """An episode that a client at home has played for as long as one that the server plays gets its waveform and levels too
    (server/episodewave.py), under the same rules. A place alone says nothing: it may have been set by hand, or told days later."""
    for who, number, at, position in places:
        begun, since, was, last = _plays.pop((who, number), (position, at, position, at))
        if not (0 <= at - last <= STRETCH and 0 <= position - was <= (at - last) * FASTEST + 5):
            begun, since, was = position, at, position  # paused for long, or moved
        _plays[who, number] = begun, since, position, at
        for old in list(_plays)[:-20]:
            _plays.pop(old, None)
        if position == was or now - at > STRETCH:
            continue
        episodeahead.client_plays()
        if min(position - begun, at - since) >= episodewave.WAITS and not profiles.setting("incognito", who):
            with contextlib.suppress(sqlite3.Error):  # the lines are taken
                episodewave.want(number, who)


def _seen(c, line_id: str) -> bool:
    return c.execute("SELECT 1 FROM u.outbox_seen WHERE id = ?", (line_id,)).fetchone() is not None


def _number(v) -> float | None:
    return float(v) if isinstance(v, (int, float)) and not isinstance(v, bool) and abs(v) < 1e12 and math.isfinite(v) else None


def _need_number(v, most: float = 1e12) -> float:
    n = _number(v)
    if n is None or n < 0:
        raise _Refused("line")
    return min(n, most)


def _name(v) -> str:
    if not isinstance(v, str) or not v or len(v) > NAME or "\0" in v or not _writable(v):
        raise _Refused("line")
    return v


def _writable(v: str) -> bool:
    try:
        v.encode("utf-8")
    except UnicodeEncodeError:  # half of a character: SQLite cannot keep it
        return False
    return True


def _text(v) -> str:
    return " ".join(v.split())[:TEXT] if isinstance(v, str) and _writable(v) else ""


def _once(names) -> list[str]:
    return list(dict.fromkeys(names))


class _Batch:
    """The lines of one request, inside the database's lock."""

    def __init__(self, now: float, off: float):
        self.now, self.off = now, off
        self.said: list[tuple] = []  # likes for the open pages, once they are written
        self.listens = 0
        self.places: list[tuple[str, int, float, float]] = []  # of episodes: who, which, when, how far
        self._spellings: dict[str, dict[str, list[str]]] = {}

    def times(self, lines: list) -> list[float]:
        """When each line was written, by the server's clock: a like's or a tag's `at`, a listen's end. The client sends them in the
        order it wrote them, so one whose time cannot be right (a clock never set, or later than now), or is the next one's too, was just before the next."""
        out, after, said = [], self.now + JUST_BEFORE, None
        for line in reversed(lines):
            t = _number(line.get("ended" if line.get("what") == "listen" else "at")) if isinstance(line, dict) else None
            if t is not None:
                same, said = t == said, t
                t += self.off
                after = t if FIRST <= t <= self.now and not same else after - JUST_BEFORE
            out.append(min(after, self.now))
        return out[::-1]

    def line(self, c, line, at: float, only: str = "") -> dict:
        line_id = line.get("id") if isinstance(line, dict) else None
        if not isinstance(line_id, str) or not ID_RE.fullmatch(line_id):
            return {"id": line_id if isinstance(line_id, str) and _writable(line_id) else "", "is": "refused", "why": "line"}
        if _seen(c, line_id):
            return {"id": line_id, "is": "known"}
        try:
            # everything that can be wrong with a line is found before its first write
            how = {"listen": self._listen, "like": self._like, "tag": self._tag, "episode": self._episode, "bookmark": self._bookmark}.get(
                str(line.get("what"))
            )
            if not how:
                raise _Refused("unknown" if isinstance(line.get("what"), str) else "line")
            who = line.get("profile")
            if not isinstance(who, str):
                raise _Refused("line")
            if not profiles.exists(who) or (only and who != only):
                raise _Refused("profile")
            taken, was, names = how(c, line, who, at)
        except _Refused as e:
            return {"id": line_id, "is": "refused", "why": str(e)}
        c.execute("INSERT INTO u.outbox_seen (id, seen_at) VALUES (?, ?)", (line_id, self.now))
        answer = {"id": line_id, "is": "taken" if taken else "older"}
        if len(names) == 1 and names[0] != was:
            answer["now_at"] = names[0]
        return answer

    # ── the five kinds: (changed something, the name given, the names it goes by now) ──

    def _like(self, c, line: dict, who: str, at: float) -> tuple[bool, str, list[str]]:
        _need_number(line.get("at"))
        if line.get("kind") == "episode":
            return self._like_episode(c, line, who, at)
        kind, key, on = line.get("kind"), _name(line.get("key")), line.get("on")
        if kind not in ("album", "track") or not isinstance(on, bool):
            raise _Refused("line")
        if kind == "track":
            names = self._names(c, kind, key, at)
            taken = [k for k in names if userdata.like_at(c, who, kind, k, on, at)]
            self.said += [(who, kind, k, on) for k in taken]
            return bool(taken), key, names
        taken = False
        albums = self._albums(c, key, at)
        for name, shown, follow in albums:
            if userdata.like_at(c, who, kind, name, on, at):
                taken = True
                self.said += [(who, kind, k, on) for k in (follow(who, on, "") if follow else shown)]
        return taken, key, _once(k for _name, shown, _follow in albums for k in shown)

    def _like_episode(self, c, line: dict, who: str, at: float) -> tuple[bool, str, list[str]]:
        if not podcasts.ready():
            raise _Refused("off")
        on = line.get("on")
        if not isinstance(on, bool):
            raise _Refused("line")
        there = podcasts.said_later(c, who, line.get("podcast"), line.get("episode"), line.get("title"), line.get("published"), ended=not on)
        if there is None:
            raise _Refused("episode")
        taken = podcasts.like_at(c, who, there, on, at)
        if taken:
            self.said.append((who, "episode", str(line["episode"]), on))
        return taken, "", []

    def _bookmark(self, c, line: dict, who: str, at: float) -> tuple[bool, str, list[str]]:
        _need_number(line.get("at"))
        try:
            return podcastmarks.said_later(c, who, line, at), "", []
        except podcasts.Off:
            raise _Refused("off") from None
        except podcasts.NotHere:
            raise _Refused("episode") from None
        except podcastmarks.Full:
            raise _Refused("full") from None
        except ValueError:
            raise _Refused("line") from None

    def _tag(self, c, line: dict, who: str, at: float) -> tuple[bool, str, list[str]]:
        _need_number(line.get("at"))
        key, on, tag = _name(line.get("album")), line.get("on"), line.get("tag")
        tag = userdata.clean_tag(tag) if isinstance(tag, str) and _writable(tag) else ""
        if not tag or not isinstance(on, bool):
            raise _Refused("line")
        albums = self._albums(c, key, at)
        if on and not any(userdata.tag_fits(c, name, tag, at) for name, _shown, _follow in albums):
            raise _Refused("full")
        taken = False
        for name, _shown, follow in albums:
            if userdata.tag_at(c, who, name, tag, on, at):
                taken = True
                if follow:
                    follow(who, on, tag)
        return taken, key, _once(k for _name, shown, _follow in albums for k in shown)

    def _listen(self, c, line: dict, who: str, at: float) -> tuple[bool, str, list[str]]:
        path, outcome = _name(line.get("track")), line.get("outcome")
        if outcome not in ("finished", "skipped", "stopped"):
            raise _Refused("line")
        heard, position = _need_number(line.get("heard"), LONGEST), _need_number(line.get("position"), LONGEST)
        start = _need_number(line.get("from", 0), LONGEST)
        first, length = _need_number(line.get("at")), _need_number(line.get("ended")) - _need_number(line.get("at"))
        if first + self.off < FIRST or not heard <= length <= heard + PAUSES:
            length = heard  # the clock was set during it: what was heard is what is known
        ended, began = at, at - length
        album = line.get("album")
        names = self._names(c, "track", path, began)
        albums = self._names(c, "album", _name(album), began) if album else [""]
        told = {
            "path": names[0],
            "key": albums[0],
            "title": _text(line.get("title")) or path.rpartition("/")[2],
            "artist": _text(line.get("artist")),
            "album": _text(line.get("album_title")),
            "duration": max(0.0, _number(line.get("duration")) or 0.0),
        }
        history.add_listen(c, told, who, began, ended, start, position, heard, outcome, _text(line.get("device")))
        self.listens += 1
        return True, path, names[:1]

    def _episode(self, c, line: dict, who: str, at: float) -> tuple[bool, str, list[str]]:
        if not podcasts.ready():
            raise _Refused("off")
        _need_number(line.get("at"))
        position, played = _need_number(line.get("position"), podcasts.LONGEST), line.get("played")
        if not isinstance(played, bool):
            raise _Refused("line")
        there = podcasts.said_later(c, who, line.get("podcast"), line.get("episode"), line.get("title"), line.get("published"))
        if there is None:
            raise _Refused("episode")
        if played or position >= podcasts.HEARD:  # by hand or by ear: a line does not say which
            podcasts.heard(c, who, line["podcast"], at)
        taken = podcasts.place_at(c, who, there, position, played, at)
        if taken and not played:
            self.places.append((who, line["episode"], at, position))
        return taken, "", []

    # ── what it is called now ──

    def _names(self, c, kind: str, name: str, at: float) -> list[str]:
        """The names a track or an album goes by now, of one that was called `name` at that time: several when an album was
        split since. One found nowhere keeps its name, as the data of an album that is away does; if a scan finds it
        in another folder later, it goes along (server/moved.py)."""
        olds = c.execute("SELECT new, at FROM u.old_names WHERE kind = ? AND old = ? ORDER BY new", (kind, name)).fetchall()
        later = [r for r in olds if r["at"] > at]
        if later:  # given up after that, the first time: whatever has had this name since is something else
            names = [r["new"] for r in later if r["at"] == min(x["at"] for x in later)]
        elif self._here(c, kind, name) or not olds:
            names = [name]
        else:
            names = [r["new"] for r in olds if r["at"] == max(x["at"] for x in olds)]
        return [n if self._here(c, kind, n) else self._spelled(c, kind, n) for n in names]

    @staticmethod
    def _here(c, kind: str, name: str) -> bool:
        if kind == "track":
            return c.execute("SELECT 1 FROM tracks WHERE path = ?", (name,)).fetchone() is not None
        return c.execute("SELECT 1 FROM albums WHERE key = ? UNION ALL SELECT 1 FROM tracks WHERE home_key = ? LIMIT 1", (name, name)).fetchone() is not None

    def _albums(self, c, key: str, at: float) -> list[tuple]:
        """The albums that a like or a tag of `key` is written on: (the key, the ones the page shows for it, what has to follow). A disc
        of a set the owner made is shown as the set, which has a like and tags of its own: said after the set was made, it is for the
        set; said before, it is the disc's, and the set follows. The other way round for a set that was taken apart since."""
        out = []
        for name in self._names(c, "album", key, at):
            apart = albumsets.set_apart(c, name)
            if apart and at < apart["ungrouped"]:
                out.append((name, albumsets.discs_of(c, apart), partial(albumsets.apart_changed, c, apart)))
                continue
            for album in albumsets.discs_of(c, apart) if apart else [name]:
                r = c.execute("SELECT a.key FROM tracks t JOIN albums a ON a.id = t.album_id WHERE t.home_key = ? LIMIT 1", (album,)).fetchone()
                shown = r["key"] if r else album
                made = albumsets.set_of_disc(c, album) if shown != album else None
                if made and at < made["created"]:
                    out.append((album, [shown], lambda who, on, tag, made=made, shown=shown: [shown] if albumsets.disc_changed(c, made, who, on, tag) else []))
                else:
                    out.append((shown, [shown], None))
        return out

    def _spelled(self, c, kind: str, name: str) -> str:
        """The library's spelling of the same name (accents, server/spelling.py). All the names are read once for a request."""
        if kind not in self._spellings:
            sql = "SELECT path FROM tracks" if kind == "track" else "SELECT key FROM albums UNION SELECT home_key FROM tracks"
            self._spellings[kind] = forms = {}
            for (n,) in c.execute(sql).fetchall():
                forms.setdefault(spelling.same(n), []).append(n)
        found = self._spellings[kind].get(spelling.same(name), [])
        return found[0] if len(found) == 1 else name
