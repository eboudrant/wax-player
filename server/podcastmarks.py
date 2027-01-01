"""
wax-player: bookmarks in the episodes of podcasts
A place in an episode that somebody wants to find again, with a color and a few words if they like. Each profile's own, like all it does with
podcasts (server/podcasts.py), and in no answer about anybody else, no log and no search. The client makes a mark's id at the tap, so one that
is told twice, now and later (server/outbox.py), is one mark. An id stays with its episode and its place, whatever is said later: only the color and the words
change, each by the later time.

A mark that is taken away stays away, whatever is told of it later: nothing of it is kept but its id, for a year.
"""

import re
import time
import unicodedata
import zlib

from server import database, podcasts, profiles

MARKS_SCHEMA = """
CREATE TABLE IF NOT EXISTS u.podcast_marks (  -- goes with the following, as the likes and the places do
    profile    TEXT NOT NULL,
    id         TEXT NOT NULL,                 -- made by the client
    episode    INTEGER NOT NULL,              -- 0: taken away
    position   REAL NOT NULL,
    color      TEXT NOT NULL DEFAULT '',
    color_at   REAL NOT NULL DEFAULT 0,       -- the last word about it
    comment    TEXT NOT NULL DEFAULT '',
    comment_at REAL NOT NULL DEFAULT 0,
    changed    REAL NOT NULL,                 -- when it was made, or taken away
    PRIMARY KEY (profile, id)
) WITHOUT ROWID;
CREATE INDEX IF NOT EXISTS u.podcast_marks_episode ON podcast_marks(episode, profile);
"""

ID_RE = re.compile(r"[A-Za-z0-9]{32}")
COLORS = ("", "yellow", "green", "blue", "pink")
LETTERS = 200  # of the words
IN_ONE = 200  # marks in an episode
MOST = 5000  # of a profile; and as many that were taken away are remembered
GONE_DAYS = 365

FULL = "This episode has 200 bookmarks already"
FULL_ALL = "There are 5,000 bookmarks already"


class Full(podcasts.PodcastError):
    pass


def clean(text) -> str:
    """The words as they are kept: line breaks stay, no other control character does. ValueError for what is no text."""
    if not isinstance(text, str):
        raise ValueError("comment is text")
    text = text.encode("utf-8", "ignore").decode("utf-8").replace("\r\n", "\n").replace("\r", "\n")  # no half of a character
    return "".join(ch for ch in text.replace("\t", " ") if ch == "\n" or unicodedata.category(ch) != "Cc").strip()


def is_place(position) -> bool:
    return type(position) in (int, float) and 0 <= position <= podcasts.LONGEST  # none for what is no number, too


def _json(row) -> dict:
    return {"id": row["id"], "episode": podcasts.number(row["episode"]), "position": row["position"], "color": row["color"], "comment": row["comment"]}


def of(row: int) -> list[dict]:
    """The marks of the request's profile in an episode it may see, by their place."""
    return [_json(r) for r in database.query("SELECT * FROM u.podcast_marks WHERE profile = wax_profile() AND episode = ? ORDER BY position, id", (row,))]


def turn(row: int) -> int:
    """A number that is another one after each change to the marks of the request's profile in this episode, 0 for none: with the state of what
    plays (player.state), so that a client reads them again when somebody marked a place on another device. It says nothing of the marks."""
    said = database.query(
        "SELECT COUNT(*) AS n, TOTAL(changed) AS made, TOTAL(color_at) AS color, TOTAL(comment_at) AS comment FROM u.podcast_marks"
        " WHERE +profile = wax_profile() AND episode = ?",  # +: by the index of the episode, not through all marks of the profile
        (row,),
    )[0]
    return zlib.crc32(repr([said[k] for k in ("n", "made", "color", "comment")]).encode()) or 1 if said["n"] else 0


def _here(c, who: str, mark: str):
    return c.execute("SELECT * FROM u.podcast_marks WHERE profile = ? AND id = ?", (who, mark)).fetchone()


# ── by hand ──


def _episode(c, who: str, asked, names: dict) -> int:
    """The row of an episode this profile may see; or that it names, as in the outbox: an "Undo" in one that left its feed, where the mark was
    all this profile had."""
    try:
        return podcasts.of_mine(asked)["id"]
    except podcasts.NotHere:
        row = podcasts.said_later(c, who, names.get("podcast"), asked, names.get("title"), names.get("published"))
        if row is None:
            raise
        return row


def change(body: dict) -> dict:
    """Makes a mark, or changes the color or the words of one that is here."""
    mark, color, comment = body.get("id"), body.get("color"), body.get("comment")
    if not isinstance(mark, str) or not ID_RE.fullmatch(mark):
        raise podcasts.PodcastError("id has 32 letters and digits")
    if color is not None and (not isinstance(color, str) or color not in COLORS):
        raise podcasts.PodcastError("There is no such color")
    if comment is not None:
        try:
            comment = clean(comment)
        except ValueError as e:
            raise podcasts.PodcastError(str(e)) from None
        if len(comment) > LETTERS:
            raise podcasts.PodcastError(f"The text is too long: {LETTERS} characters at most")
    who, now = profiles.chosen(profiles.current()), time.time()
    with database.lock():
        c = database.conn()
        old = _here(c, who, mark)
        if old and not old["episode"]:
            return {"id": mark, "gone": True}
        if not old and "position" not in body:
            raise podcasts.NotHere
        row = _episode(c, who, podcasts.number(old["episode"]) if old else body.get("episode"), body)
        if not old and not is_place(body["position"]):
            raise podcasts.PodcastError("position is a number of seconds")
        try:
            c.execute(  # by hand: the last word, whatever the clock says
                "UPDATE u.podcast_marks SET color_at = CASE WHEN ? THEN 0 ELSE color_at END, comment_at = CASE WHEN ? THEN 0 ELSE comment_at END"
                " WHERE profile = ? AND id = ?",
                (color is not None, comment is not None, who, mark),
            )
            write(c, who, mark, row, old["position"] if old else body["position"], color, comment, now)
            c.commit()
        except Exception:
            c.rollback()
            raise
        return _json(_here(c, who, mark))


def take_away(mark) -> dict:
    """Always works: also when podcasts are switched off, or this one is no longer followed. One that is not known is written down too: the line
    that makes it may still be on its way (server/outbox.py)."""
    if not isinstance(mark, str) or not ID_RE.fullmatch(mark):
        raise podcasts.PodcastError("id has 32 letters and digits")
    who = profiles.chosen(profiles.current())
    with database.lock():
        c = database.conn()
        gone(c, who, mark, time.time())
        c.commit()
    return {"id": mark, "gone": True}


# ── inside the database's lock, for both ways; the caller commits ──


def write(c, who: str, mark: str, row: int, position: float, color: str | None, comment: str | None, at: float) -> bool:
    """A mark as it was at that time; None: nothing was said of it. True when that changed something. Who follows the podcast was looked at."""
    new = not _here(c, who, mark)
    if new:
        for sql, values, most, why in (
            ("SELECT COUNT(*) FROM u.podcast_marks WHERE profile = ? AND episode = ?", (who, row), IN_ONE, FULL),
            ("SELECT COUNT(*) FROM u.podcast_marks WHERE profile = ? AND episode > 0", (who,), MOST, FULL_ALL),
        ):
            if c.execute(sql, values).fetchone()[0] >= most:
                raise Full(why)
        c.execute("INSERT INTO u.podcast_marks (profile, id, episode, position, changed) VALUES (?, ?, ?, ?, ?)", (who, mark, row, round(position, 1), at))
    said = 0
    if color is not None:
        said += c.execute(
            "UPDATE u.podcast_marks SET color = ?, color_at = ? WHERE profile = ? AND id = ? AND episode > 0 AND color_at < ?", (color, at, who, mark, at)
        ).rowcount
    if comment is not None:
        said += c.execute(
            "UPDATE u.podcast_marks SET comment = ?, comment_at = ? WHERE profile = ? AND id = ? AND episode > 0 AND comment_at < ?",
            (comment, at, who, mark, at),
        ).rowcount
    return new or said > 0


def gone(c, who: str, mark: str, at: float) -> bool:
    """Taken away, for good. One that is not here yet too: the line that makes it may come later."""
    taken = (
        c.execute(
            "INSERT INTO u.podcast_marks (profile, id, episode, position, changed) VALUES (?, ?, 0, 0, ?)"
            " ON CONFLICT(profile, id) DO UPDATE SET episode = 0, position = 0, color = '', color_at = 0,"
            " comment = '', comment_at = 0, changed = excluded.changed"
            " WHERE episode > 0",
            (who, mark, at),
        ).rowcount
        > 0
    )
    if taken:  # at once: `tidy` comes only now and then, and anybody may send ids that nobody knows
        c.execute(
            "DELETE FROM u.podcast_marks WHERE profile = ? AND id IN"
            " (SELECT id FROM u.podcast_marks WHERE profile = ? AND episode = 0 ORDER BY changed DESC, id LIMIT -1 OFFSET ?)",
            (who, who, MOST),
        )
    return taken


def said_later(c, who: str, line: dict, at: float) -> bool:
    """A line of the outbox. ValueError: it makes no sense; podcasts.NotHere: no such episode, or not this profile's; Full."""
    mark = line.get("mark")
    if not isinstance(mark, str) or not ID_RE.fullmatch(mark):
        raise ValueError("mark")
    if line.get("gone") is True:
        return gone(c, who, mark, at)
    if not podcasts.ready():
        raise podcasts.Off
    color, comment = line.get("color"), line.get("comment")
    if "gone" in line or not is_place(line.get("position")) or not (color is None or isinstance(color, str)):
        raise ValueError("line")
    comment = None if comment is None else clean(comment)[:LETTERS].strip()  # nobody can be asked for a shorter one
    row = podcasts.said_later(c, who, line.get("podcast"), line.get("episode"), line.get("title"), line.get("published"))
    if row is None:
        raise podcasts.NotHere
    old = _here(c, who, mark)
    if old and not old["episode"]:
        return False
    return write(c, who, mark, row, line["position"], None if color is None else color if color in COLORS else "", comment, at)


def tidy(c) -> None:
    """With podcasts.tidy: those of who no longer follows, and what was taken away long ago."""
    c.execute(
        "DELETE FROM u.podcast_marks /* every profile */ WHERE episode > 0 AND NOT EXISTS (SELECT 1 FROM u.podcast_episodes e"
        " JOIN u.podcast_follows f ON f.podcast = e.podcast WHERE e.id = podcast_marks.episode AND f.profile = podcast_marks.profile)"
    )
    c.execute("DELETE FROM u.podcast_marks /* every profile */ WHERE episode = 0 AND changed < ?", (time.time() - GONE_DAYS * 86400,))
