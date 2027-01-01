"""
wax-player: Discogs, for the link on an album's page and as a source of covers (server/covers.py): in the picker, and for an album where
the other places had none

The link: MusicBrainz often knows the album's Discogs page (server/metadata.py keeps it). For the other albums a
background pass searches Discogs by artist and title, as strictly as the MusicBrainz lookup, and remembers the result
in user.db (u.album_discogs, keyed by album key). A link from MusicBrainz always wins.

The API answers nothing without an account: the owner pastes a personal access token in Settings > Services. It is kept
in data/discogs.json (mode 0600), sent to api.discogs.com only (never to the image host, never along a redirect), and
never to the page or into a backup. Without a token this module does nothing but build links.

Discogs allows 60 requests a minute, counted per address: another app on the same machine shares them. The background
pass stays at BACKGROUND_PER_MIN and steps back when little is left, so the cover picker always has room.
"""

from __future__ import annotations

import json
import os
import re
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
from collections import Counter, deque
from pathlib import Path

from server import config, database, metadata

API = "https://api.discogs.com"  # moved to a fake server in tests
SITE = "https://www.discogs.com"
PER_MIN = 55
BACKGROUND_PER_MIN = 30
LOW_REMAINING = 15  # the background pass waits a minute when Discogs says fewer requests are left than this
MAX_WAIT = 10  # seconds the cover picker waits for its turn before giving up
RETRY_NOT_FOUND_DAYS = 30
MAX_IMAGES = 6  # of a master or release: the front, then the back, the labels...

DISCOGS_SCHEMA = """
CREATE TABLE IF NOT EXISTS u.album_discogs (
    album_key  TEXT PRIMARY KEY,
    kind       TEXT NOT NULL,               -- master / release; '' = searched, nothing close enough
    discogs_id INTEGER NOT NULL DEFAULT 0,
    checked_at REAL NOT NULL
);
"""


class DiscogsError(Exception):
    def __init__(self, message: str, status: int = 502):
        super().__init__(message)
        self.status = status


# ── the token ─────────────────────────────────────────────

_lock = threading.Lock()
_refused = False  # Discogs said no to the saved token (revoked, or made again)


def _file() -> Path:
    return config.DATA_DIR / "discogs.json"


def _load() -> dict:
    try:
        d = json.loads(_file().read_text())
        return d if isinstance(d, dict) else {}
    except (OSError, ValueError):
        return {}


def _save(d: dict) -> None:
    f = _file()
    tmp = f.with_suffix(".tmp")
    fd = os.open(tmp, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
    with os.fdopen(fd, "w") as out:
        json.dump(d, out)
    os.replace(tmp, f)


def configured() -> bool:
    return bool(_load().get("token"))


def enabled() -> bool:
    """Discogs may be asked: there is a token, and online lookups are on."""
    return config.METADATA_ONLINE and configured()


def set_token(token: str) -> None:
    """Keep a token once Discogs has accepted it."""
    global _refused
    token = token.strip()
    if not re.fullmatch(r"[A-Za-z0-9_-]{20,200}", token):
        raise ValueError("this does not look like a Discogs personal access token")
    try:
        who = request("/oauth/identity", token=token)
    except DiscogsError as e:
        if e.status == 401:
            raise ValueError("Discogs refused this token") from e
        raise
    with _lock:
        _save({"token": token, "username": str(who.get("username", ""))})
        _refused = False
    request_pass()


def forget_token() -> None:
    """The links found so far stay."""
    global _refused
    with _lock:
        _file().unlink(missing_ok=True)
        _refused = False


def state() -> dict:
    """What the page may see: never the token."""
    d = _load()
    on = bool(d.get("token"))
    return {
        "configured": on,
        "username": d.get("username", "") if on else "",
        "error": "Discogs refuses the saved token: make a new one and paste it here" if on and _refused else "",
        "online": config.METADATA_ONLINE,
        "search": dict(_pass),
    }


# ── HTTP ──────────────────────────────────────────────────

_rate = threading.Lock()
_sent: deque[float] = deque()  # when the requests of the last minute were sent
_hold = {"all": 0.0, "background": 0.0}  # no request before this time (429, or little left)


def _wait_turn(background: bool) -> None:
    """Take a slot of the last minute's requests; waits for one, the cover picker only MAX_WAIT seconds."""
    limit = BACKGROUND_PER_MIN if background else PER_MIN
    started = time.monotonic()
    while True:
        with _rate:
            now = time.monotonic()
            while _sent and _sent[0] <= now - 60:
                _sent.popleft()
            until = max(_hold["all"], _hold["background"]) if background else _hold["all"]
            if len(_sent) >= limit:
                until = max(until, _sent[len(_sent) - limit] + 60)
            if until <= now:
                _sent.append(now)
                return
        if not background and until - started > MAX_WAIT:
            raise DiscogsError("Discogs allows only so many requests a minute: try again in a moment", 429)
        time.sleep(min(until - now, 1) + 0.01)


def _note_remaining(headers) -> None:
    try:
        left = int(headers.get("X-Discogs-Ratelimit-Remaining", ""))
    except (TypeError, ValueError):
        return
    if left < LOW_REMAINING:
        with _rate:
            _hold["background"] = time.monotonic() + 60


def request(path: str, params: dict | None = None, background: bool = False, token: str = "") -> dict:
    """GET from the API as JSON; {} when there is no such thing (404)."""
    global _refused
    saved = not token
    token = token or _load().get("token", "")
    if not token:
        raise DiscogsError("no Discogs token", 409)
    url = f"{API}{path}" + (f"?{urllib.parse.urlencode(params)}" if params else "")
    if not url.startswith(("https://", "http://127.0.0.1")):  # Discogs over https; a fake server on localhost in tests
        raise DiscogsError("refused url")
    _wait_turn(background)
    req = urllib.request.Request(url, headers={"User-Agent": metadata.USER_AGENT, "Accept": "application/json"})
    req.add_unredirected_header("Authorization", f"Discogs token={token}")
    try:
        with urllib.request.urlopen(req, timeout=20) as r:  # nosec B310 - https only, checked above
            _note_remaining(r.headers)
            data = json.loads(r.read() or b"{}")
            return data if isinstance(data, dict) else {}
    except urllib.error.HTTPError as e:
        _note_remaining(e.headers)
        e.close()
        if e.code == 404:
            return {}
        if e.code == 401:
            if saved:
                _refused = True
            raise DiscogsError("Discogs refuses the token: see Settings > Services", 401) from e
        if e.code == 429:
            with _rate:
                _hold["all"] = time.monotonic() + 60
            raise DiscogsError("Discogs asks to slow down: try again in a minute", 429) from e
        raise DiscogsError(f"Discogs answered with an error ({e.code})") from e
    except (OSError, ValueError) as e:
        raise DiscogsError(f"Discogs could not be reached: {getattr(e, 'reason', e)}") from e


# ── matching ──────────────────────────────────────────────


def _clean_artist(name: str) -> str:
    """'Air (9)*' -> 'Air': Discogs numbers artists of the same name, and stars a name written another way."""
    return re.sub(r"\s*\(\d+\)", "", name).replace("*", "").strip()


def _splits(text: str):
    """A search result's title is "Artist - Title"; either may hold a " - " of its own: every way to read it."""
    parts = text.split(" - ")
    for i in range(1, len(parts)):
        yield _clean_artist(" - ".join(parts[:i])), " - ".join(parts[i:])


def _is_various(name: str) -> bool:
    return not name or name.casefold() in metadata.VARIOUS


def _best(results: list[dict], title: str, artist: str, folder_words: str, year: int) -> int:
    """The id of the result that is the album, or 0. Same rules as metadata.find_release_group: close title and artist;
    a compilation only matches Various Artists, or an artist its folder names."""
    best, best_score = 0, 0.0
    for r in results:
        for who, what in _splits(str(r.get("title", ""))):
            t = metadata._similar(metadata.clean_title(what), title)
            if t < 0.8 or metadata.other_number(what, title):
                continue
            if _is_various(artist):
                named = bool(metadata._norm(who)) and f" {metadata._norm(who)} " in folder_words
                if not (_is_various(who) or named):
                    continue
                score = t + (0.5 if named else 0.0)
            else:
                a = metadata._similar(who, artist)
                if a < 0.6:
                    continue
                score = t + a
            score += 0.3 if year and str(r.get("year", "")) == str(year) else 0.0
            if score > best_score and str(r.get("id", "")).isdigit():
                best, best_score = int(r["id"]), score
    return best


def find(title: str, artist: str, folder: str = "", year: int = 0, background: bool = False) -> tuple[str, int]:
    """The album's Discogs page: ("master" or "release", id), or ("", 0) when nothing is close enough."""
    title = metadata.clean_title(title)
    if not title.strip():
        return "", 0
    name = folder.rstrip("/").rpartition("/")[2].replace("_", " ")
    asks = [{"artist": "Various" if _is_various(artist) else artist, "release_title": title}]
    if _is_various(artist):  # then with the folder's other words: who mixed or compiled it
        words = [w for w in re.findall(r"[^\W_]+", re.sub(re.escape(title), " ", name, flags=re.I)) if not w.isdigit()]
        if words:
            asks.append({"q": " ".join(words[:8]), "release_title": title})
    for kind in ("master", "release"):  # the album first; one that was released once has no master
        results = []
        for ask in asks:
            results += request("/database/search", {"type": kind, "per_page": 15, **ask}, background).get("results", [])
        found = _best(results, title, artist, f" {metadata._norm(name)} ", year)
        if found:
            return kind, found
    return "", 0


# ── the album's link ──────────────────────────────────────


def parse(url: str) -> tuple[str, int]:
    """https://www.discogs.com/master/333041-Air-Moon-Safari -> ("master", 333041); ("", 0) for anything else."""
    m = re.match(r"https?://(?:www\.)?discogs\.com/(?:[a-z-]+/)?(master|release)/(\d+)", url)
    return (m.group(1), int(m.group(2))) if m else ("", 0)


def page(album_key: str, info: dict | None = None) -> tuple[str, int]:
    """Where the album is on Discogs: what MusicBrainz says, else what the search found."""
    info = metadata.get_info(album_key) if info is None else info
    for link in (info or {}).get("links", []):
        if link.get("type") == "Discogs" and parse(link.get("url", ""))[0]:
            return parse(link["url"])
    rows = database.query("SELECT kind, discogs_id FROM u.album_discogs WHERE album_key = ? AND kind != ''", (album_key,))
    return (rows[0]["kind"], rows[0]["discogs_id"]) if rows else ("", 0)


def page_url(album_key: str, info: dict | None = None) -> str:
    kind, n = page(album_key, info)
    return f"{SITE}/{kind}/{n}" if kind else ""


def look_up(album: dict, background: bool = False) -> bool:
    """Search for an album (key, title, artist, folder, year) and remember the answer; whether it was found."""
    kind, n = find(album["title"], album["artist"], album["folder"], album["year"], background)
    with database.lock():
        c = database.conn()
        c.execute(
            "INSERT INTO u.album_discogs (album_key, kind, discogs_id, checked_at) VALUES (?, ?, ?, ?)"
            " ON CONFLICT(album_key) DO UPDATE SET kind = excluded.kind, discogs_id = excluded.discogs_id, checked_at = excluded.checked_at",
            (album["key"], kind, n, time.time()),
        )
        c.commit()
    return bool(kind)


def refresh(album_id: int) -> None:
    """The owner asked for the album's info again: the search too, unless MusicBrainz has the link. Best effort."""
    rows = database.query("SELECT key, title, artist, folder, year FROM albums WHERE id = ?", (album_id,))
    if not rows or not enabled() or _musicbrainz_link(rows[0]["key"]):
        return
    try:
        look_up(rows[0])
    except DiscogsError as e:
        print(f"  discogs: {e}")  # what was found before stays


def _musicbrainz_link(album_key: str) -> bool:
    return any(link.get("type") == "Discogs" for link in (metadata.get_info(album_key) or {}).get("links", []))


# ── background pass: albums MusicBrainz gave no link for ──

_pass = {"running": False, "done": 0, "total": 0, "found": 0}
_trigger = threading.Event()


def albums_to_find() -> list[dict]:
    """Looked up on MusicBrainz already, without a Discogs link there, never searched here (or long ago); newest first."""
    rows = database.query(
        "SELECT a.id, a.key, a.title, a.artist, a.folder, a.year FROM albums a JOIN u.album_info i ON i.album_key = a.key"
        " LEFT JOIN u.album_discogs d ON d.album_key = a.key"
        " WHERE (d.album_key IS NULL OR (d.kind = '' AND d.checked_at < ?))"
        " AND NOT EXISTS (SELECT 1 FROM json_each(i.data, '$.links') l WHERE json_extract(l.value, '$.type') = 'Discogs')"
        " ORDER BY a.added_at DESC",
        (time.time() - RETRY_NOT_FOUND_DAYS * 86400,),
    )
    from server import scanner

    arriving = scanner.arriving_album_ids()
    return [r for r in rows if r["id"] not in arriving]


def run_pass() -> int:
    """Search for every album without a link. Stops when Discogs refuses the token or cannot be reached: the albums
    left are searched at the next pass."""
    todo = albums_to_find()
    _pass.update(running=True, done=0, total=len(todo), found=0)
    failures = 0
    try:
        for i, album in enumerate(todo, 1):
            if not enabled():
                break
            try:
                _pass["found"] += look_up(album, background=True)
                failures = 0
            except DiscogsError as e:
                failures += 1
                if e.status == 401 or failures >= 3:
                    print(f"  discogs: {e}")
                    break
            _pass["done"] = i
    finally:
        _pass["running"] = False
    return _pass["done"]


_had_none: set[tuple] = set()  # (album, title, its page) without a front: not asked for again until the server starts anew
_not_read: Counter[tuple] = Counter()  # the same -> how often its picture could not be had
READS = 2  # tries of one picture


def run_cover_pass() -> int:
    """A cover for each album that has a page here, and none at the other places. How many were found. Ends like `run_pass`."""
    from server import covers, scanner

    found = failures = 0
    arriving = scanner.arriving_album_ids()
    for album in covers.not_found():
        at = (album["key"], album["title"], *page(album["key"]))
        if album["id"] in arriving or not at[2] or at in _had_none:
            continue
        if not enabled():
            break
        try:
            url = cover_of(album)
            if url and covers.choose(album["id"], url=url, source="discogs", auto=True):
                found += 1
                scanner.albums_changed()
            elif not url:
                _had_none.add(at)
            failures = 0
        except KeyError:  # the album is gone
            continue
        except (DiscogsError, covers.CoverError) as e:
            failures += 1
            if isinstance(e, covers.CoverError):  # the page was there, its picture not
                _not_read[at] += 1
                if _not_read[at] >= READS:
                    _had_none.add(at)
            if getattr(e, "status", 0) == 401 or failures >= 3:
                print(f"  discogs: {e}")
                break
    return found


def request_pass() -> None:
    _trigger.set()


def start_background() -> None:
    """Its own thread: the first pass takes a while, and must not hold up the album info of new music."""

    def loop():
        while True:
            _trigger.wait()
            _trigger.clear()
            if not enabled():
                continue
            try:
                n = run_pass()
                if n:
                    print(f"  discogs: searched for {n} albums, {_pass['found']} found")
                n = run_cover_pass()
                if n:
                    print(f"  discogs: a cover for {n} albums")
            except Exception as e:  # noqa: BLE001 - keep the worker alive
                print(f"  discogs pass failed: {e}")

    threading.Thread(target=loop, name="discogs", daemon=True).start()


# ── covers (server/covers.py) ─────────────────────────────


def _has_image(url) -> bool:
    return isinstance(url, str) and url.startswith("https://") and not url.split("?")[0].endswith(".gif")  # spacer.gif: no image


def _images(item: dict, title: str) -> list[dict]:
    """The images of a master or release, the front first."""
    images = [i for i in item.get("images") or [] if isinstance(i, dict) and _has_image(i.get("uri", ""))]
    images.sort(key=lambda i: i.get("type") != "primary")
    out = []
    for n, i in enumerate(images[:MAX_IMAGES], 1):
        size = f"{i['width']} × {i['height']}" if i.get("width") and i.get("height") else ""
        thumb = i.get("uri150", "")
        out.append(
            {
                "source": "discogs",
                "label": title if n == 1 else f"Image {n}",
                "detail": size,
                "thumb": thumb if _has_image(thumb) else i["uri"],
                "url": i["uri"],
            }
        )
    return out


def _detail(*parts) -> str:
    return " · ".join(str(p) for p in parts if p)


def covers(album: dict, query: str, limit: int) -> list[dict]:
    """Covers of the album's Discogs page: its images, then the front of each pressing. Typed words, or an album
    Discogs does not seem to have: what a search finds."""
    kind, n = ("", 0) if query else page(album["key"])
    out: list[dict] = []
    if kind:
        item = request(f"/{kind}s/{n}")
        out = _images(item, item.get("title", ""))
        if kind == "master" and item:
            for v in request(f"/masters/{n}/versions", {"per_page": 50}).get("versions", []):
                if _has_image(v.get("thumb", "")) and str(v.get("id", "")).isdigit():
                    detail = _detail(str(v.get("released", ""))[:4], v.get("country"), v.get("format"))
                    # the list has small images only: the full one is asked for when the owner picks it (image_of)
                    out.append({"source": "discogs", "label": v.get("title", ""), "detail": detail, "thumb": v["thumb"], "url": f"discogs:release/{v['id']}"})
        if out:
            return out[:limit]
    words = query or f"{'' if _is_various(album['artist']) else album['artist']} {metadata.clean_title(album['title'])}"
    for r in request("/database/search", {"type": "release", "q": words.strip(), "per_page": limit}).get("results", []):
        if _has_image(r.get("cover_image", "")):
            thumb = r.get("thumb", "")
            formats = ", ".join(dict.fromkeys(r.get("format") or []))
            out.append(
                {
                    "source": "discogs",
                    "label": r.get("title", ""),
                    "detail": _detail(r.get("year"), r.get("country"), formats),
                    "thumb": thumb if _has_image(thumb) else r["cover_image"],
                    "url": r["cover_image"],
                }
            )
    return out[:limit]


def cover_of(album: dict) -> str:
    """The front on the album's own page, for the search that nobody looks at; "" when there is none, or the page is of another one of a series."""
    kind, n = page(album["key"])
    item = request(f"/{kind}s/{n}", background=True) if kind else {}
    if not metadata.same_numbers(str(item.get("title", "")), album["title"]):
        return ""
    fronts = [i["uri"] for i in item.get("images") or [] if isinstance(i, dict) and i.get("type") == "primary" and _has_image(i.get("uri", ""))]
    return fronts[0] if fronts else ""


def image_of(ref: str) -> str:
    """The image address of a pressing picked from the list ("discogs:release/123")."""
    m = re.fullmatch(r"discogs:release/(\d+)", ref)
    images = _images(request(f"/releases/{m.group(1)}"), "") if m else []
    if not images:
        raise DiscogsError("this pressing has no image", 404)
    return images[0]["url"]
