"""
wax-player: the record label an album came out on first ("the original label"), from MusicBrainz
MusicBrainz keeps the label with each release (an edition: a country, a year, a reissue), not with the album, so the
editions of an album that server/metadata.py has matched already are asked for, one or two requests for each album.
All that is sent is the album's number at MusicBrainz, never a title, a file's name or anything of the owner.
Stored in user.db (u.album_labels, by album key), so that a rescan keeps it. Read as a list of labels, each with its albums (`listing`), and
with an album (`named`); names that differ only in capitals, accents or "Records" are one label there.
"""

from __future__ import annotations

import json
import re
import threading
import time
import unicodedata
import urllib.parse
from collections import Counter

from server import config, database, metadata

RETRY_NONE_DAYS = 30  # an album without a label there is asked for again
PER_PAGE = 100  # the most that MusicBrainz gives at once
MAX_PAGES = 10
PAUSE = 2.0  # seconds between two albums: nobody waits for this, and others use MusicBrainz too
MAX_FAILURES = 5  # in a row: MusicBrainz is away, or too busy for us
GO_ON_AFTER = 3600.0  # seconds until those that failed are asked again
A_DAY = 86400.0  # ... when nothing was answered at all
MAX_LABELS = 5  # of one release: a small label and the large one behind it
LONGEST = 200  # characters of a name
NO_LABEL = "157afde4-4bf5-4039-8ad2-5a15acc85176"  # MusicBrainz's "[no label]": the artist published it alone

LABELS_SCHEMA = """
CREATE TABLE IF NOT EXISTS u.album_labels (
    album_key  TEXT PRIMARY KEY,
    mbid       TEXT NOT NULL,               -- the release group asked for: another one is asked for anew
    labels     TEXT NOT NULL DEFAULT '[]',  -- JSON: [{"id", "name"}], the first one first; [] = asked, none there
    released   TEXT NOT NULL DEFAULT '',    -- the date of the release they are from, as MusicBrainz gives it
    checked_at REAL NOT NULL
);
"""

_ID = re.compile(r"[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")
_DATE = re.compile(r"[0-9]{4}(-[0-9]{2}(-[0-9]{2})?)?")
_trigger = threading.Event()
_failed: dict[str, float] = {}  # release groups that were not answered, and when


# ── which label ───────────────────────────────────────────


def _date(release: dict) -> str:
    """The date as far as it is known: "1994-??-06" is 1994. "" without a year."""
    date = release.get("date")
    if not isinstance(date, str) or not _DATE.match(date):
        return ""
    return date if _DATE.fullmatch(date) else date[:4]


def _order(date: str) -> str:
    """To sort by: "1999" alone comes after the days known in 1999, "1999-05" after those known in May."""
    return (date + "-99-99")[:10]


def _named(release: dict) -> tuple[tuple[str, str], ...] | None:
    """(id, name) of a release's labels; () when it came out without one; None when MusicBrainz does not know."""
    known, out = False, {}
    for line in release.get("label-info") or []:
        label = line.get("label") if isinstance(line, dict) else None
        if not isinstance(label, dict) or not isinstance(label.get("id"), str) or not isinstance(label.get("name"), str):
            continue
        name = " ".join("".join(c if c.isprintable() else " " for c in label["name"]).split())[:LONGEST]
        if not _ID.fullmatch(label["id"]) or not name:
            continue
        known = True
        if label["id"] != NO_LABEL:
            out.setdefault(label["id"], name)  # twice when it has two catalogue numbers
    return tuple(out.items())[:MAX_LABELS] if known else None


def first_label(releases: list[dict]) -> tuple[list[dict], str]:
    """The labels of the first release, and its date. When its label is not known, the next one of the same year is asked;
    a later year is another edition, whose label says nothing about the first. Of several on one day (one for each
    country) the labels that most of them name."""
    official = [r for r in releases if isinstance(r, dict) and r.get("status") in (None, "", "Official")]
    dated = sorted((r for r in official if _date(r)), key=lambda r: _order(_date(r)))
    if dated:
        year = _date(dated[0])[:4]
        for day in dict.fromkeys(_date(r) for r in dated if _date(r)[:4] == year):
            named = [n for r in dated if _date(r) == day and (n := _named(r)) is not None]
            if named:
                return _said(_most(named)), day
        return [], ""
    named = {n for r in official if (n := _named(r)) is not None}
    return (_said(named.pop()), "") if len(named) == 1 else ([], "")  # no date anywhere: only when they all agree


def _most(named: list[tuple]) -> tuple:
    """The label that most of these releases have, with the others of the release it is on most often. "No label" only when
    no release names one."""
    named = [n for n in named if n]
    if not named:
        return ()
    first = Counter(i for n in named for i, _ in n).most_common(1)[0][0]  # the first one met when several are named as often
    return Counter(n for n in named if any(i == first for i, _ in n)).most_common(1)[0][0]


def _said(labels: tuple) -> list[dict]:
    return [{"id": i, "name": name} for i, name in labels]


# ── asking ────────────────────────────────────────────────


def releases(mbid: str) -> list[dict]:
    """Every release of a release group, with its labels. An answer that is not whole raises: half of the releases would
    give a later edition's label, and one that is found is not asked for again."""
    if not _ID.fullmatch(mbid):
        raise ValueError("not a MusicBrainz number")
    out: list[dict] = []
    for _ in range(MAX_PAGES):
        params = {"release-group": mbid, "inc": "labels", "fmt": "json", "limit": PER_PAGE, "offset": len(out)}
        answer = metadata.http_json(f"{metadata.MB}/release?{urllib.parse.urlencode(params)}")
        page, count = answer.get("releases"), answer.get("release-count")
        if not isinstance(page, list) or not isinstance(count, int) or (not page and len(out) < count):
            raise ValueError("not a list of releases")
        out += page
        if len(out) >= count:
            break
    return out


def _store(album_key: str, mbid: str, found: list[dict], released: str) -> None:
    with database.lock():
        c = database.conn()
        c.execute(
            "INSERT INTO u.album_labels (album_key, mbid, labels, released, checked_at) VALUES (?, ?, ?, ?, ?)"
            " ON CONFLICT(album_key) DO UPDATE SET mbid = excluded.mbid, labels = excluded.labels, released = excluded.released,"
            " checked_at = excluded.checked_at",
            (album_key, mbid, json.dumps(found, ensure_ascii=False), released, time.time()),
        )
        c.commit()


def of_album(album_key: str) -> list[dict]:
    """[{"id", "name"}] of an album, the first one first. None once it is matched with another album, or with none, until
    that one was asked for."""
    rows = database.query(
        "SELECT l.labels FROM u.album_labels l JOIN u.album_info i ON i.album_key = l.album_key"
        " WHERE l.album_key = ? AND i.status = 'found' AND json_extract(i.data, '$.mbid') = l.mbid",
        (album_key,),
    )
    return json.loads(rows[0]["labels"]) if rows else []


# ── which albums a label has ──────────────────────────────

_RECORDS = re.compile(r"(?<=[^\W_])\W+(?:records|recordings)$")


def one(name: str) -> str:
    """What a label is known by here: "Polydor", "polydor" and "Polydor Records" are one. MusicBrainz keeps some twice, one for each
    company that had the name. "Virgin France" is another one than "Virgin"."""
    kept: list[str] = []
    latin = False
    for c in unicodedata.normalize("NFKD", name):
        if not unicodedata.combining(c):
            latin = c < "\u0250"
        elif latin:
            continue  # an accent; in other scripts such a mark makes another letter
        kept.append(c)
    plain = " ".join(unicodedata.normalize("NFC", "".join(kept)).casefold().split())
    return _RECORDS.sub("", plain) or plain


_OF = (  # the albums (a) with the labels under their own key, and a set's with those of its discs
    "SELECT a.id, l.labels, {own} AS own, {place} AS place FROM albums a {discs} JOIN u.album_labels l ON l.album_key = {key}"
    " JOIN u.album_info i ON i.album_key = l.album_key"
    " WHERE i.status = 'found' AND json_extract(i.data, '$.mbid') = l.mbid AND l.labels != '[]' AND {which}"
)
_DISCS = "JOIN set_discs d ON d.album_key = a.key"


def _asked(which: str) -> str:
    alone = _OF.format(own=1, place=0, discs="", key="a.key", which=which)
    return f"{alone} UNION ALL {_OF.format(own=0, place='d.position', discs=_DISCS, key='d.disc_key', which=which)} ORDER BY 1, 4"


def _by_album(album: int | None = None) -> dict[int, dict[str, str]]:
    """An album -> its labels as {what it is known by: its name there}, the first one first. A set that has labels of its own says those."""
    found: dict[int, dict[str, str]] = {}
    theirs: dict[int, dict[str, str]] = {}
    rows = database.query(_asked("1")) if album is None else database.query(_asked("a.id = ?"), (album, album))
    for r in rows:
        mine = (found if r["own"] else theirs).setdefault(r["id"], {})
        for label in json.loads(r["labels"]):
            mine.setdefault(one(label["name"]), label["name"])
    return {**theirs, **found}


def named(album: int) -> list[dict]:
    """[{"id", "name"}] of one album, for its page. The id is the one it has in `listing`."""
    return [{"id": i, "name": name} for i, name in _by_album(album).get(album, {}).items()]


def listing() -> list[dict]:
    """Every label with the numbers of its albums, those with the most first. Its name is the one that most of them have."""
    albums: dict[str, list[int]] = {}
    names: dict[str, Counter] = {}
    for album, mine in sorted(_by_album().items()):
        for i, name in mine.items():
            albums.setdefault(i, []).append(album)
            names.setdefault(i, Counter())[name] += 1
    out = [{"id": i, "name": min(names[i], key=lambda n: (-names[i][n], len(n), n)), "count": len(a), "albums": a} for i, a in albums.items()]
    return sorted(out, key=lambda x: (-x["count"], x["id"]))


# ── in the background ─────────────────────────────────────


def albums_to_ask() -> list[dict]:
    """Matched at MusicBrainz, and never asked for its label, asked under another match, or long ago without an answer;
    the discs of a set too; the newest first, and those that failed last after all others: they must not keep them from their turn."""
    rows = database.query(
        "SELECT a.id, a.key, json_extract(i.data, '$.mbid') AS mbid FROM"
        " (SELECT id, key, added_at FROM albums UNION ALL SELECT album_id, disc_key, added_at FROM set_discs) a JOIN u.album_info i ON i.album_key = a.key"
        " LEFT JOIN u.album_labels l ON l.album_key = a.key"
        " WHERE i.status = 'found' AND json_extract(i.data, '$.mbid') IS NOT NULL"
        " AND (l.album_key IS NULL OR l.mbid != json_extract(i.data, '$.mbid') OR (l.labels = '[]' AND l.checked_at < ?))"
        " ORDER BY a.added_at DESC, a.id",
        (time.time() - RETRY_NONE_DAYS * A_DAY,),
    )
    return sorted((r for r in rows if isinstance(r["mbid"], str) and _ID.fullmatch(r["mbid"])), key=lambda r: _failed.get(r["mbid"], 0.0))


_state = {"running": False, "done": 0, "total": 0}
_changes = 0  # of this start: each album that got its answer, and each beginning and end of a pass


def state() -> dict:
    """How far the asking is: of all the albums, those there is nothing more to ask about. Two numbers, no album's name."""
    return dict(_state)


def progress() -> tuple[int, bool]:
    """(how often the answers here or `state` changed, whether a pass goes on), from memory, for `news`."""
    return _changes, _state["running"]


def _changed(**now) -> None:
    global _changes
    _state.update(now)
    _changes += 1  # after it: who looks in between learns it at the next look


def run_pass() -> tuple[int, int, bool]:
    """Ask for every album that needs it: (how many got an answer, how many have a label, whether all of them were
    answered). Two copies of an album are asked for once. One that fails is left for the next pass."""
    answers: dict[str, tuple | None] = {}  # None: failed
    todo = albums_to_ask()
    if not todo:
        return 0, 0, True
    total = database.query("SELECT (SELECT COUNT(*) FROM albums) + (SELECT COUNT(*) FROM set_discs) AS n")[0]["n"]
    _changed(running=True, done=total - len(todo), total=total)
    try:
        return _ask_for(todo, answers)
    finally:
        _changed(running=False)


def _ask_for(todo: list[dict], answers: dict[str, tuple | None]) -> tuple[int, int, bool]:
    done = found = failures = 0
    for album in todo:
        mbid = album["mbid"]
        if mbid not in answers:
            while metadata.state()["running"] and config.METADATA_ONLINE:
                time.sleep(PAUSE)  # new music first: both share the one request a second
            if not config.METADATA_ONLINE:
                return done, found, True
            try:
                answers[mbid] = first_label(releases(mbid))
                _failed.pop(mbid, None)
                failures = 0
            except Exception as e:  # noqa: BLE001 - the network, an answer that breaks off or has another shape: that album alone
                answers[mbid], _failed[mbid] = None, time.time()
                failures += 1
                print(f"  labels: no answer for album {album['id']} ({e.__class__.__name__}), asked again later")
                if failures >= MAX_FAILURES:
                    print(f"  labels: MusicBrainz does not answer ({e.__class__.__name__}), going on later")
                    return done, found, False
            time.sleep(PAUSE)
        if answers[mbid] is not None:
            _store(album["key"], mbid, *answers[mbid])  # a full disk ends the pass: no request after request that cannot be kept
            done, found = done + 1, found + bool(answers[mbid][0])
            _changed(done=_state["done"] + 1)
    return done, found, None not in answers.values()


def request_pass() -> None:
    _trigger.set()


def _turn() -> float | None:
    """One pass; the seconds until the next one, None when nothing is left to ask."""
    if not config.METADATA_ONLINE:
        return None
    try:
        done, found, whole = run_pass()
    except Exception as e:  # noqa: BLE001 - keep the worker alive
        print(f"  labels pass failed: {e}")
        return A_DAY
    if done:
        print(f"  labels: asked for {done} albums, {found} found")
    return None if whole else GO_ON_AFTER if done else A_DAY


def start_background() -> None:
    """Its own thread: the first pass takes an hour or more, and must not hold up the album info of new music."""

    def loop():
        wait = None
        while True:
            _trigger.wait(wait)
            _trigger.clear()
            wait = _turn()

    threading.Thread(target=loop, name="labels", daemon=True).start()
