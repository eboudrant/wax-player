"""
wax-player: the record label an album came out on first ("the original label"), from MusicBrainz
MusicBrainz keeps the label with each release (an edition: a country, a year, a reissue), not with the album, so the
editions of an album that server/metadata.py has matched already are asked for, one or two requests for each album.
All that is sent is the album's number at MusicBrainz, never a title, a file's name or anything of the owner.
Stored in user.db (u.album_labels, by album key), so that a rescan keeps it. Nothing shows it yet.
"""

from __future__ import annotations

import json
import re
import threading
import time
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
_DATE = re.compile(r"\d{4}(-\d{2}(-\d{2})?)?")
_trigger = threading.Event()


# ── which label ───────────────────────────────────────────


def _date(release: dict) -> str:
    date = release.get("date")
    return date if isinstance(date, str) and _DATE.fullmatch(date) else ""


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
    """The labels that most releases have; the same ones in another order are the same."""
    counted = Counter(frozenset(i for i, _ in n) for n in named)
    most = max(counted.values())
    return min(n for n in named if counted[frozenset(i for i, _ in n)] == most)


def _said(labels: tuple) -> list[dict]:
    return [{"id": i, "name": name} for i, name in labels]


# ── asking ────────────────────────────────────────────────


def releases(mbid: str) -> list[dict]:
    """Every release of a release group, with its labels."""
    if not _ID.fullmatch(mbid):
        raise ValueError("not a MusicBrainz number")
    out: list[dict] = []
    for _ in range(MAX_PAGES):
        params = {"release-group": mbid, "inc": "labels", "fmt": "json", "limit": PER_PAGE, "offset": len(out)}
        answer = metadata.http_json(f"{metadata.MB}/release?{urllib.parse.urlencode(params)}")
        page = answer.get("releases") or []
        out += page
        if not page or len(out) >= int(answer.get("release-count") or 0):
            break
    return out


def look_up(album_key: str, mbid: str) -> bool:
    """Ask for one album and remember the answer; whether it has a label."""
    labels, released = first_label(releases(mbid))
    with database.lock():
        c = database.conn()
        c.execute(
            "INSERT INTO u.album_labels (album_key, mbid, labels, released, checked_at) VALUES (?, ?, ?, ?, ?)"
            " ON CONFLICT(album_key) DO UPDATE SET mbid = excluded.mbid, labels = excluded.labels, released = excluded.released,"
            " checked_at = excluded.checked_at",
            (album_key, mbid, json.dumps(labels, ensure_ascii=False), released, time.time()),
        )
        c.commit()
    return bool(labels)


def of_album(album_key: str) -> list[dict]:
    """[{"id", "name"}] of an album, the first one first."""
    rows = database.query("SELECT labels FROM u.album_labels WHERE album_key = ?", (album_key,))
    return json.loads(rows[0]["labels"]) if rows else []


# ── in the background ─────────────────────────────────────


def albums_to_ask() -> list[dict]:
    """Matched at MusicBrainz, and never asked for its label, asked under another match, or long ago without an answer;
    the newest first."""
    rows = database.query(
        "SELECT a.id, a.key, json_extract(i.data, '$.mbid') AS mbid FROM albums a JOIN u.album_info i ON i.album_key = a.key"
        " LEFT JOIN u.album_labels l ON l.album_key = a.key"
        " WHERE i.status = 'found' AND json_extract(i.data, '$.mbid') IS NOT NULL"
        " AND (l.album_key IS NULL OR l.mbid != json_extract(i.data, '$.mbid') OR (l.labels = '[]' AND l.checked_at < ?))"
        " ORDER BY a.added_at DESC, a.id",
        (time.time() - RETRY_NONE_DAYS * A_DAY,),
    )
    return [r for r in rows if isinstance(r["mbid"], str) and _ID.fullmatch(r["mbid"])]


def run_pass() -> tuple[int, int, bool]:
    """Ask for every album that needs it: (how many were asked, how many have a label, whether it came to the end).
    An album that fails is left for the next pass."""
    asked = found = failures = 0
    whole = True
    for album in albums_to_ask():
        while metadata.state()["running"] and config.METADATA_ONLINE:
            time.sleep(PAUSE)  # new music first: both share the one request a second
        if not config.METADATA_ONLINE:
            return asked, found, True
        try:
            found += look_up(album["key"], album["mbid"])
            asked, failures = asked + 1, 0
        except (OSError, ValueError, TypeError, AttributeError) as e:  # the network, or an answer of another shape
            whole, failures = False, failures + 1
            if failures >= MAX_FAILURES:
                print(f"  labels: MusicBrainz does not answer ({e.__class__.__name__}), going on later")
                break
        time.sleep(PAUSE)
    return asked, found, whole


def request_pass() -> None:
    _trigger.set()


def start_background() -> None:
    """Its own thread: the first pass takes an hour or more, and must not hold up the album info of new music."""

    def loop():
        wait = None
        while True:
            _trigger.wait(wait)
            _trigger.clear()
            wait = None
            if not config.METADATA_ONLINE:
                continue
            try:
                asked, found, whole = run_pass()
                wait = None if whole else GO_ON_AFTER if asked else A_DAY
                if asked:
                    print(f"  labels: asked for {asked} albums, {found} found")
            except Exception as e:  # noqa: BLE001 - keep the worker alive
                print(f"  labels pass failed: {e}")

    threading.Thread(target=loop, name="labels", daemon=True).start()
