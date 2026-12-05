"""
wax-player: album editorial from open sources, fetched after each scan
  1. MusicBrainz identifies the album (release group) from its artist and title: release date, type, genres, and links
     (Wikidata, Discogs, AllMusic, published reviews). MusicBrainz asks for at most one request per second.
  2. Wikidata gives the Wikipedia article in the chosen language (METADATA_LANG, then English).
  3. Wikipedia gives the editorial: the introduction and the prose sections (background, recording, reception...).
     Wikipedia text is CC BY-SA: the UI always shows the source and links to the article.
AllMusic is not used (no public API, scraping is against its terms); it is only linked when MusicBrainz knows the page.
Results are stored in user.db (u.album_info), keyed by album key, so they survive rescans.
"""

from __future__ import annotations

import difflib
import json
import re
import threading
import time
import urllib.error
import urllib.parse
import urllib.request

from server import config, database

USER_AGENT = "wax-player/0.1 (+https://github.com/eboudrant/wax-player)"
MB = "https://musicbrainz.org/ws/2"
MIN_SCORE = 90
RETRY_NOT_FOUND_DAYS = 30
RETRY_ERROR_DAYS = 1
MAX_EDITORIAL_CHARS = 20000
# When the album has no article in METADATA_LANG or English, any of these is better than nothing
FALLBACK_LANGS = ("fr", "de", "es", "it", "ja", "nl", "pt", "sv")

# Wikipedia sections worth reading next to an album (lowercase prefixes, several languages)
KEEP_SECTIONS = (
    "background", "recording", "production", "composition", "music", "writing", "release", "promotion", "reception",
    "critical reception", "legacy", "style", "themes", "artwork", "concept", "lyrics", "accolades", "impact",
    "genèse", "enregistrement", "accueil", "réception", "contexte", "composition", "postérité", "style musical",
)  # fmt: skip

_mb_lock = threading.Lock()
_mb_last = 0.0
_state = {"running": False, "done": 0, "total": 0, "current": "", "found": 0}
_trigger = threading.Event()


def state() -> dict:
    return dict(_state)


# ── HTTP ──────────────────────────────────────────────────


def http_json(url: str, tries: int = 3) -> dict:
    """GET JSON with the project User-Agent; retries on rate limits and server errors."""
    if not url.startswith("https://"):
        raise ValueError(f"refusing non-HTTPS URL: {url}")
    global _mb_last
    for attempt in range(tries):
        if url.startswith(MB):
            with _mb_lock:  # MusicBrainz: one request per second for the whole process
                wait = 1.1 - (time.time() - _mb_last)
                if wait > 0:
                    time.sleep(wait)
                _mb_last = time.time()
        req = urllib.request.Request(url, headers={"User-Agent": USER_AGENT, "Accept": "application/json"})
        try:
            with urllib.request.urlopen(req, timeout=20) as r:  # nosec B310 - https only, checked above
                return json.loads(r.read())
        except urllib.error.HTTPError as e:
            if e.code == 404:
                return {}
            if e.code in (429, 500, 502, 503, 504) and attempt + 1 < tries:
                time.sleep(2 * (attempt + 1))
                continue
            raise
        except (urllib.error.URLError, TimeoutError, ValueError):
            if attempt + 1 < tries:
                time.sleep(2 * (attempt + 1))
                continue
            raise
    return {}


# ── matching ──────────────────────────────────────────────

_NOISE = re.compile(
    r"\s*[\(\[\{][^\)\]\}]*(remaster|deluxe|edition|expanded|bonus|flac|mp3|320|web|cd|vinyl|japan|anniversary|reissue|pre-order)[^\)\]\}]*[\)\]\}]",
    re.I,
)


def clean_title(title: str) -> str:
    """'Colours (Japan)' -> 'Colours'; 'Moon Safari [Deluxe Edition]' -> 'Moon Safari'."""
    t = _NOISE.sub("", title or "")
    t = re.sub(r"\s*-\s*(EP|Single)$", "", t, flags=re.I)
    return " ".join(t.split()) or (title or "")


def _norm(s: str) -> str:
    return re.sub(r"[^\w]+", " ", (s or "").casefold()).strip()


def _similar(a: str, b: str) -> float:
    return difflib.SequenceMatcher(None, _norm(a), _norm(b)).ratio()


def _lucene(s: str) -> str:
    return re.sub(r'([+\-&|!(){}\[\]^"~*?:\\/])', r"\\\1", s)


def find_release_group(title: str, artist: str) -> dict | None:
    """Best MusicBrainz release group for an album, or None when nothing is close enough."""
    title = clean_title(title)
    various = not artist or artist.casefold() in ("various artists", "various", "va")
    q = f'releasegroup:"{_lucene(title)}"' + ("" if various else f' AND artist:"{_lucene(artist)}"')
    data = http_json(f"{MB}/release-group/?{urllib.parse.urlencode({'query': q, 'fmt': 'json', 'limit': 5})}")
    best, best_score = None, 0.0
    for rg in data.get("release-groups", []):
        if int(rg.get("score", 0)) < MIN_SCORE:
            continue
        credit = " ".join(a.get("name", "") for a in rg.get("artist-credit", []))
        score = _similar(rg.get("title", ""), title) + (1.0 if various else _similar(credit, artist))
        if _similar(rg.get("title", ""), title) >= 0.8 and (various or _similar(credit, artist) >= 0.6) and score > best_score:
            best, best_score = rg, score
    return best


# ── Wikipedia ─────────────────────────────────────────────


def _wikipedia_title(wikidata_url: str, langs: list[str]) -> tuple[str, str] | None:
    qid = wikidata_url.rstrip("/").rsplit("/", 1)[-1]
    if not re.fullmatch(r"Q\d+", qid):
        return None
    data = http_json(f"https://www.wikidata.org/wiki/Special:EntityData/{qid}.json")
    links = next(iter(data.get("entities", {}).values()), {}).get("sitelinks", {})
    for lang in langs:
        if f"{lang}wiki" in links:
            return lang, links[f"{lang}wiki"]["title"]
    return None


def split_sections(text: str) -> tuple[str, list[dict]]:
    """Plain-text Wikipedia extract -> (introduction, kept sections with their sub-sections merged)."""
    parts = re.split(r"^(={2,})\s*(.+?)\s*\1\s*$", text, flags=re.M)
    lead = parts[0].strip()
    sections: list[dict] = []
    current = None
    for i in range(1, len(parts), 3):
        level, title, body = len(parts[i]), parts[i + 1].strip(), parts[i + 2].strip()
        if level == 2:
            keep = title.casefold().startswith(KEEP_SECTIONS)
            current = {"title": title, "text": body} if keep else None
            if current:
                sections.append(current)
        elif current is not None and body:  # sub-section of a kept section
            current["text"] = f"{current['text']}\n\n{body}".strip()
    sections = [s for s in sections if s["text"]]
    total, kept = len(lead), []
    for s in sections:
        if total + len(s["text"]) > MAX_EDITORIAL_CHARS:
            break
        kept.append(s)
        total += len(s["text"])
    return lead, kept


def wikipedia_article(lang: str, title: str) -> dict:
    params = {"action": "query", "prop": "extracts", "explaintext": 1, "exsectionformat": "wiki", "titles": title,
              "format": "json", "formatversion": 2, "redirects": 1}  # fmt: skip
    data = http_json(f"https://{lang}.wikipedia.org/w/api.php?{urllib.parse.urlencode(params)}")
    page = (data.get("query", {}).get("pages") or [{}])[0]
    text = page.get("extract", "")
    if not text or page.get("missing"):
        return {}
    lead, sections = split_sections(text)
    real = page.get("title", title)
    return {
        "wikipedia_lang": lang,
        "wikipedia_title": real,
        "wikipedia_url": f"https://{lang}.wikipedia.org/wiki/{urllib.parse.quote(real.replace(' ', '_'))}",
        "lead": lead,
        "sections": sections,
    }


# ── one album ─────────────────────────────────────────────

LINK_TYPES = {"discogs": "Discogs", "allmusic": "AllMusic", "review": "Review", "wikidata": "Wikidata"}


def fetch_album_info(title: str, artist: str) -> dict:
    """Everything we can find for one album. status: found / not_found."""
    rg = find_release_group(title, artist)
    if not rg:
        return {"status": "not_found"}
    detail = http_json(f"{MB}/release-group/{rg['id']}?inc=url-rels+genres&fmt=json")
    info = {
        "status": "found",
        "mbid": rg["id"],
        "first_release_date": detail.get("first-release-date") or rg.get("first-release-date", ""),
        "primary_type": detail.get("primary-type") or rg.get("primary-type", ""),
        "genres": [g["name"] for g in sorted(detail.get("genres", []), key=lambda g: -g.get("count", 0))][:8],
        "links": [{"type": "MusicBrainz", "url": f"https://musicbrainz.org/release-group/{rg['id']}"}],
    }
    wikidata = ""
    for rel in detail.get("relations", []):
        url = rel.get("url", {}).get("resource", "")
        if rel.get("type") == "wikidata":
            wikidata = url
        if rel.get("type") in LINK_TYPES and url.startswith("https://") and all(link["url"] != url for link in info["links"]):
            info["links"].append({"type": LINK_TYPES[rel["type"]], "url": url})
    kept, seen = [], set()
    for link in info["links"]:  # one Discogs / AllMusic link is enough; several reviews are fine
        if link["type"] == "Review" or link["type"] not in seen:
            kept.append(link)
            seen.add(link["type"])
    info["links"] = kept
    langs = list(dict.fromkeys([config.METADATA_LANG, "en", *FALLBACK_LANGS]))
    if wikidata:
        found = _wikipedia_title(wikidata, langs)
        if found:
            info.update(wikipedia_article(*found))
    return info


# ── storage ───────────────────────────────────────────────

INFO_SCHEMA = """
CREATE TABLE IF NOT EXISTS u.album_info (
    album_key   TEXT PRIMARY KEY,
    status      TEXT NOT NULL,              -- found / not_found / error
    data        TEXT NOT NULL DEFAULT '{}', -- JSON: mbid, dates, genres, links, wikipedia lead + sections
    fetched_at  REAL NOT NULL,
    error       TEXT NOT NULL DEFAULT ''
);
"""


def store(album_key: str, info: dict, error: str = "") -> None:
    status = "error" if error else info.get("status", "not_found")
    data = {k: v for k, v in info.items() if k != "status"}
    with database.lock():
        c = database.conn()
        c.execute(
            "INSERT INTO u.album_info (album_key, status, data, fetched_at, error) VALUES (?, ?, ?, ?, ?)"
            " ON CONFLICT(album_key) DO UPDATE SET status = excluded.status, data = excluded.data,"
            " fetched_at = excluded.fetched_at, error = excluded.error",
            (album_key, status, json.dumps(data, ensure_ascii=False), time.time(), error[:500]),
        )
        c.commit()


def get_info(album_key: str) -> dict | None:
    rows = database.query("SELECT status, data, fetched_at FROM u.album_info WHERE album_key = ?", (album_key,))
    if not rows:
        return None
    return {"status": rows[0]["status"], "fetched_at": rows[0]["fetched_at"], **json.loads(rows[0]["data"])}


def enrich(album_id: int) -> dict | None:
    rows = database.query("SELECT id, key, title, artist FROM albums WHERE id = ?", (album_id,))
    if not rows:
        return None
    a = rows[0]
    try:
        info = fetch_album_info(a["title"], a["artist"])
        store(a["key"], info)
    except Exception as e:  # noqa: BLE001 - network or parsing problem: record it, retry later
        old = get_info(a["key"])
        if old and old.get("status") == "found":
            return old  # a failed refresh keeps the editorial found earlier
        store(a["key"], {}, error=str(e) or e.__class__.__name__)
    return get_info(a["key"])


def albums_to_fetch() -> list[int]:
    """Albums never looked up, or worth another try; most recently added first."""
    now = time.time()
    rows = database.query(
        "SELECT a.id FROM albums a LEFT JOIN u.album_info i ON i.album_key = a.key"
        " WHERE i.album_key IS NULL OR (i.status = 'not_found' AND i.fetched_at < ?) OR (i.status = 'error' AND i.fetched_at < ?)"
        " ORDER BY a.added_at DESC",
        (now - RETRY_NOT_FOUND_DAYS * 86400, now - RETRY_ERROR_DAYS * 86400),
    )
    return [r["id"] for r in rows]


def run_pass() -> int:
    todo = albums_to_fetch()
    _state.update(running=True, done=0, total=len(todo), found=0)
    try:
        for i, album_id in enumerate(todo, 1):
            info = enrich(album_id)
            if info and info.get("status") == "found":
                _state["found"] += 1
            _state["done"] = i
    finally:
        _state.update(running=False, current="")
    return len(todo)


def request_pass() -> None:
    _trigger.set()


def start_background() -> None:
    """Fetch editorial after each scan (the scanner calls request_pass), and once at startup."""
    if not config.METADATA_ONLINE:
        return

    def loop():
        while True:
            _trigger.wait()
            _trigger.clear()
            try:
                from server import boxsets, libraries, scanner

                if boxsets.run_pass():  # before the album info: a box set is looked up as one album
                    scanner.rebuild_albums()
                    database.rebuild_search_index()
                    scanner.refresh_art(libraries.roots(), progress=False)
                    print(f"  box sets: {boxsets.state()['found']} found, albums regrouped")
                n = run_pass()
                if n:
                    print(f"  album info: looked up {n} albums, {_state['found']} found")
                from server import covers

                n = covers.run_auto_pass()  # after the info pass: it uses the MusicBrainz matches
                if n:
                    print(f"  covers: looked for {n} albums, {covers.auto_state()['found']} found")
            except Exception as e:  # noqa: BLE001 - keep the worker alive
                print(f"  album info pass failed: {e}")

    threading.Thread(target=loop, name="album-info", daemon=True).start()
