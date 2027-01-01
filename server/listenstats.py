"""
wax-player: detailed listening statistics, from the listening history (u.listens, see history.py)
Four groups: over time (days, streaks, sessions), when (weekday by hour), what (genres, decades, formats, quality,
age of the music, share of the library) and how (skips, completion, albums played start to finish).
Time is "seconds heard" everywhere, so a skipped track weighs what was heard of it. Days and hours are the listener's,
from the name of the time zone the browser sends: summer and winter each have their own time.
The same computation runs in the demo (demo/fake-api.js listeningStats): keep both in step.
"""

from __future__ import annotations

import datetime
import re
import time
import zoneinfo
from collections import Counter, defaultdict

from server import database
from server.libstats import _format_of, quality_of

SESSION_GAP = 30 * 60  # a pause longer than this starts a new listening session
TOP = 12
AGES = ("Same year", "1 to 4 years", "5 to 19 years", "20 to 49 years", "50 years or more")


def _age(listen_year: int, year: int) -> str | None:
    if not year:
        return None
    n = listen_year - year
    if n <= 0:
        return AGES[0]
    return AGES[1] if n < 5 else AGES[2] if n < 20 else AGES[3] if n < 50 else AGES[4]


def zone_of(name: str, minutes: int = 0) -> datetime.tzinfo:
    """The listener's time zone, by its name; `minutes` from UTC when there is none, or none we know."""
    if re.fullmatch(r"[A-Za-z][\w+-]*(/[\w+-]+){0,2}", name):
        try:
            return zoneinfo.ZoneInfo(name)
        except (KeyError, ValueError, OSError):  # not found, not a zone, a folder of zones
            pass
    return datetime.timezone(datetime.timedelta(minutes=minutes))


def _ranked(c: Counter, n: int | None = TOP) -> list[dict]:
    return [{"label": k, "seconds": round(v)} for k, v in c.most_common(n) if v > 0]


# When the sound began. Not started_at, where the track's own beginning would have been: hours before, for a long one that goes on. `began` keeps the
# order of the history: after a clock that was ahead it is later than the listen's own end, which then tells.
_HEARD = "CASE WHEN l.began <= l.ended_at THEN l.began ELSE MAX(l.started_at, l.ended_at - l.listened) END"


def _rows(since: float) -> list[dict]:
    # genre, year and format were not copied for the plays recorded before the history: taken from the library then;
    # without a genre tag, the first MusicBrainz genre of the album (album info)
    # the artist and album are the library's now (an album may have been corrected since), the genre and year a correction's first
    return database.query(
        f"SELECT l.id, l.track_path, CASE WHEN d.merged THEN d.album_key ELSE l.album_key END AS album_key, COALESCE({database.TITLE}, l.title) AS title,"
        f" CASE WHEN t.id IS NULL THEN l.artist ELSE {database.ARTIST} END AS artist,"  # nosec B608 - a constant
        f" COALESCE({database.ALBUM}, l.album) AS album, l.duration, {_HEARD} AS started_at, l.ended_at, l.listened,"
        " l.outcome, l.counted, COALESCE(t.edit_genre, NULLIF(l.genre, ''), NULLIF(t.genre, ''), NULLIF(a.genre, ''),"
        " json_extract(i.data, '$.genres[0]'), '') AS genre,"
        " COALESCE(t.edit_year, NULLIF(l.year, 0), NULLIF(t.year, 0), a.year, 0) AS year, COALESCE(NULLIF(l.codec, ''), t.codec, '') AS codec,"
        " COALESCE(NULLIF(l.sample_rate, 0), t.sample_rate, 0) AS sample_rate, COALESCE(NULLIF(l.bits, 0), t.bits, 0) AS bits,"
        " t.id AS track_id, a.id AS album_id, a.art_hash, a.artist AS album_artist"
        " FROM u.listens l LEFT JOIN tracks t ON t.path = l.track_path LEFT JOIN set_discs d ON d.disc_key = l.album_key"
        " LEFT JOIN albums a ON a.key = COALESCE(d.album_key, l.album_key)"
        " LEFT JOIN u.album_info i ON i.album_key = l.album_key"
        f" WHERE l.profile = wax_profile() AND {_HEARD} >= ? ORDER BY {_HEARD}, l.id",
        (since,),
    )


def compute(rows: list[dict], library: dict, now: float, zone: datetime.tzinfo = datetime.UTC, days: int | None = None) -> dict:
    """The statistics of `rows` (listens, oldest first). `library`: {"albums": n, "tracks": n, "album_tracks": {key: n}}."""

    def local(ts: float) -> datetime.datetime:
        return datetime.datetime.fromtimestamp(ts, zone)

    per_day: dict[str, list] = defaultdict(lambda: [0.0, 0])
    heat = [[0.0] * 24 for _ in range(7)]
    genres, decades, formats, quality, ages = Counter(), Counter(), Counter(), Counter(), Counter()
    tracks_heard, albums_heard, artists = set(), set(), set()
    seconds = 0.0
    plays = 0
    sessions: list[dict] = []
    for r in rows:
        heard = max(0.0, r["listened"] or 0.0)
        seconds += heard
        plays += r["counted"]
        when = local(r["started_at"])
        d = per_day[when.date().isoformat()]
        d[0] += heard
        d[1] += 1
        heat[when.weekday()][when.hour] += heard
        g = re.split(r"[,;/]", r["genre"] or "")[0].strip()
        genres[g[:1].upper() + g[1:] if g else "Unknown"] += heard
        decades[f"{r['year'] // 10 * 10}s" if r["year"] else "Unknown"] += heard
        fmt = _format_of(r["track_path"], r["codec"]) if (r["codec"] or "." in r["track_path"]) else "?"
        formats[fmt] += heard
        quality[quality_of(fmt, r["sample_rate"], r["bits"])] += heard
        age = _age(when.year, r["year"])
        if age:
            ages[age] += heard
        if r["track_id"]:
            tracks_heard.add(r["track_id"])
        if r["album_id"]:
            albums_heard.add(r["album_id"])
        artists.add(database.one_case(r["album_artist"] or r["artist"]))
        s = sessions[-1] if sessions else None
        if s and r["started_at"] - s["end"] <= SESSION_GAP:
            s["end"] = max(s["end"], r["ended_at"])
            s["seconds"] += heard
            s["listens"] += 1
        else:
            sessions.append({"start": r["started_at"], "end": r["ended_at"], "seconds": heard, "listens": 1})

    # streaks: consecutive days with some listening
    active = sorted(per_day)
    longest = run = 0
    longest_end = None
    prev = None
    for day in active:
        dd = datetime.date.fromisoformat(day)
        run = run + 1 if prev and (dd - prev).days == 1 else 1
        if run > longest:
            longest, longest_end = run, day
        prev = dd
    today = local(now).date()
    current = 0
    if prev and (today - prev).days <= 1:
        current = run
    busiest = max(per_day.items(), key=lambda kv: kv[1][0]) if per_day else None
    longest_session = max(sessions, key=lambda s: s["end"] - s["start"]) if sessions else None

    # skips and completion
    closed = [r for r in rows if r["outcome"] in ("finished", "skipped", "stopped")]
    outcomes = Counter(r["outcome"] for r in closed)
    with_dur = [r for r in closed if r["duration"] > 0]
    completion = sum(min(1.0, (r["listened"] or 0) / r["duration"]) for r in with_dur) / len(with_dur) if with_dur else None
    skipped: dict[str, dict] = {}
    for r in closed:
        e = skipped.setdefault(r["track_path"], {"title": r["title"], "artist": r["artist"], "album": r["album"], "skips": 0, "listens": 0,
                                                 "id": r["track_id"], "album_id": r["album_id"], "art_hash": r["art_hash"]})  # fmt: skip
        e["listens"] += 1
        e["skips"] += r["outcome"] == "skipped"
    most_skipped = sorted((e for e in skipped.values() if e["skips"] >= 2), key=lambda e: (-e["skips"], -e["skips"] / e["listens"], e["title"]))[:10]

    # albums played start to finish: every track of the album finished, one after the other
    full: Counter = Counter()
    album_info: dict[str, dict] = {}
    run_key, run_tracks, run_ok = None, set(), True

    def close_run():
        need = library["album_tracks"].get(run_key, 0)
        if run_key and run_ok and need >= 3 and len(run_tracks) >= need:
            full[run_key] += 1

    for r in closed:
        if r["album_key"] != run_key or r["track_path"] in run_tracks:
            close_run()
            run_key, run_tracks, run_ok = r["album_key"], set(), True
            album_info[run_key] = {"album": r["album"], "artist": r["album_artist"] or r["artist"], "id": r["album_id"], "art_hash": r["art_hash"]}
        run_tracks.add(r["track_path"])
        run_ok = run_ok and r["outcome"] == "finished"
    close_run()

    return {
        "days": days,
        "tz": round(local(now).utcoffset().total_seconds() / 60),
        "totals": {
            "seconds": round(seconds),
            "listens": len(rows),
            "plays": plays,
            "tracks": len(tracks_heard),
            "albums": len(albums_heard),
            "artists": len(artists),
            "first": rows[0]["started_at"] if rows else None,
            "days_active": len(per_day),
        },  # fmt: skip
        "per_day": [{"day": k, "seconds": round(v[0]), "listens": v[1]} for k, v in sorted(per_day.items())],
        "busiest_day": {"day": busiest[0], "seconds": round(busiest[1][0]), "listens": busiest[1][1]} if busiest else None,
        "streak": {"current": current, "longest": longest, "longest_end": longest_end},
        "longest_session": {k: round(v) for k, v in longest_session.items()} if longest_session else None,
        "sessions": len(sessions),
        "heatmap": [[round(v) for v in row] for row in heat],  # [weekday, Monday first][hour]
        "genres": _ranked(Counter(database.one_spelling(genres))),
        "decades": sorted(_ranked(decades, None), key=lambda d: (d["label"] == "Unknown", d["label"])),
        "formats": _ranked(formats, None),
        "quality": _ranked(quality, None),
        "ages": [{"label": a, "seconds": round(ages[a])} for a in AGES if ages[a]],
        "library": {"albums": len(albums_heard), "albums_total": library["albums"], "tracks": len(tracks_heard), "tracks_total": library["tracks"]},
        "outcomes": {o: outcomes[o] for o in ("finished", "skipped", "stopped")},
        "skip_rate": outcomes["skipped"] / len(closed) if closed else None,
        "completion": completion,
        "most_skipped": most_skipped,
        "full_albums": sum(full.values()),
        "top_full_albums": [{**album_info[k], "times": n} for k, n in full.most_common(10)],
    }


def listening_stats(days: int | None = None, zone: datetime.tzinfo = datetime.UTC, now: float | None = None) -> dict:
    now = time.time() if now is None else now
    since = now - days * 86400 if days else 0
    # an album "start to finish": each disc of a set the owner made counts as the album it was, a set made one disc as one album
    key = f"CASE WHEN d.merged THEN d.album_key ELSE {database.HOME_KEY} END AS key"
    per_album = f"SELECT {key}, COUNT(*) AS n FROM tracks t JOIN albums a ON a.id = t.album_id LEFT JOIN set_discs d ON d.disc_key = t.home_key GROUP BY 1"  # nosec B608 - constants
    album_tracks = {r["key"]: r["n"] for r in database.query(per_album)}
    n_tracks = database.query("SELECT COUNT(*) AS n FROM tracks WHERE album_id IS NOT NULL")[0]["n"]
    library = {"albums": database.counts()["albums"], "tracks": n_tracks, "album_tracks": album_tracks}
    return compute(_rows(since), library, now, zone, days)
