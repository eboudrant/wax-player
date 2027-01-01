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
import unicodedata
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


class TooLong(ValueError):
    pass


def http_json(url: str, tries: int = 3, most: int | None = None) -> dict:
    """GET JSON with the project User-Agent; retries on rate limits and server errors. `most`: a longer answer is a ValueError."""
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
                data = r.read() if most is None else r.read(most + 1)
                if most is not None and len(data) > most:
                    raise TooLong("a longer answer than is read")
                return json.loads(data)
        except TooLong:
            raise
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


LONGEST_TITLE = 300  # for matching: more brackets than that take the patterns long, and no album is called so


def clean_title(title: str) -> str:
    """'Colours (Japan)' -> 'Colours'; 'Moon Safari [Deluxe Edition]' -> 'Moon Safari'."""
    title = (title or "")[:LONGEST_TITLE]
    t = _NOISE.sub("", title)
    t = re.sub(r"\s*-\s*(EP|Single)$", "", t, flags=re.I)
    return " ".join(t.split()) or title


def _norm(s: str) -> str:
    return re.sub(r"[^\w]+", " ", (s or "").casefold()).strip()


def _similar(a: str, b: str) -> float:
    x, y = _norm(a), _norm(b)
    if not x or not y:  # "+" and "=": without words the signs are the title; "( )" is "()", and "…" is "..."
        p, q = ("".join(unicodedata.normalize("NFKC", s or "").split()) for s in (a, b))
        return float(p == q)
    return difflib.SequenceMatcher(None, x, y).ratio()


_YEAR = r"(?:19|20)\d\d"
_ROMAN = r"x{0,3}(?:ix|iv|v?i{0,3})"
_SHORT_YEARS = re.compile(rf"(?<![\d-])({_YEAR}|\d\d)\s*[-–/]\s*(\d\d)(?![\d-])|['’](\d\d)\b|\b(\d\d)s\b")  # "85-92", "1985-92", "'69", "80s"


def _roman(said: str) -> str:
    """Up to 39: "xiv" -> "14". What is no such number stays as it is."""
    if not said or not re.fullmatch(_ROMAN, said):
        return said
    worth = [{"x": 10, "v": 5, "i": 1}[c] for c in said]
    return str(sum(-n if n < max(worth[i:]) else n for i, n in enumerate(worth)))


def _in_digits(title: str) -> str:
    """A title with its numbers as they are written most: "10,000", "Volume V" and "Night Bus XIV" are 10000, 5 and 14. Without which of its discs it is,
    and without the words about the edition."""
    t = unicodedata.normalize("NFKC", clean_title(title)).casefold()
    t = re.sub(r"(?<=\d),(?=\d{3}\b)", "", t)
    t = re.sub(r"[(\[]\s*(?:disc|disk|cd)\s*\d+\s*[)\]]|(?:\s-|,)\s*cd\s*\d+\s*$|[\s,-]+(?:disc|disk)\s*\d+\s*$", " ", t)
    t = re.sub(r"\b(vol\.?|volume|part|pt\.?|book|no\.?)\s*([ivx]+)\b", lambda m: f"{m[1]} {_roman(m[2])}", t)
    return re.sub(r"\b[ivx]{2,}\b", lambda m: _roman(m[0]), t)


def _unlike(a: str, b: str) -> tuple[set[int], set[int]]:
    """The numbers that only one of the two has, both as `_in_digits` writes them. A year may be written short in a range, after an apostrophe, or as "80s"."""
    x, y = ({int(n) for n in re.findall(r"\d{1,9}", t)} for t in (a, b))
    only_a, only_b = x - y, y - x
    for text, mine, theirs in ((a, only_a, only_b), (b, only_b, only_a)):
        for short in {int(n) for m in _SHORT_YEARS.finditer(text) for n in m.groups() if n and len(n) == 2} & mine:
            if year := next((n for n in theirs if 1930 <= n < 2030 and n % 100 == short), 0):
                mine.discard(short)
                theirs.discard(year)
    return only_a, only_b


def same_numbers(a: str, b: str) -> bool:
    """Of a series, the very same one: "Office 97" and "Office 2007" are nearly the same letters, and two albums. A year in brackets that only one of
    them has is a word about the edition."""
    a, b = _in_digits(a), _in_digits(b)
    only_a, only_b = _unlike(a, b)
    if only_a and only_b:
        return False
    in_brackets = re.findall(r"[(\[][^)\]]*[)\]]", a if only_a else b)
    return only_a | only_b <= {int(n) for said in in_brackets for n in re.findall(rf"\b{_YEAR}\b", said)}


def other_number(a: str, b: str) -> bool:
    """Each title has a number that the other one lacks. One more on one side alone can be a year that somebody added."""
    return all(_unlike(_in_digits(a), _in_digits(b)))


def _lucene(s: str) -> str:
    return re.sub(r'([+\-&|!(){}\[\]^"~*?:\\/])', r"\\\1", s)


VARIOUS = ("various artists", "various", "va")
# 2: compilations match only Various Artists releases or the artist their folder names. Compilations matched by an
# older version are looked up again once (a title alone matched any album of that name).
MATCH_VERSION = 2
VARIOUS_MBID = "89ad4ac3-39f7-470e-963a-56509c546377"  # MusicBrainz's "Various Artists"


def _credit(rg: dict) -> str:
    return " ".join(a.get("name", "") for a in rg.get("artist-credit", []))


def _names(rg: dict) -> dict:
    """The title and the artist as MusicBrainz writes them, offered where the owner corrects an album."""
    artist = "".join(a.get("name", "") + a.get("joinphrase", "") for a in rg.get("artist-credit", []))
    return {"title": rg.get("title", ""), "artist": artist}


def _search_release_groups(q: str) -> list[dict]:
    return http_json(f"{MB}/release-group/?{urllib.parse.urlencode({'query': q, 'fmt': 'json', 'limit': 10})}").get("release-groups", [])


def find_release_group(title: str, artist: str, folder: str = "", year: int = 0) -> dict | None:
    """Best MusicBrainz release group for an album, or None when nothing is close enough.
    A compilation (no album artist, or "Various Artists") only matches a release credited to Various Artists, or to an
    artist its folder names: "fabric presents Laurent Garnier - On The Way Home" is Laurent Garnier's mix, not one of
    the many other albums called "On The Way Home"."""
    title = clean_title(title)
    if artist and artist.casefold() not in VARIOUS:
        rgs = _search_release_groups(f'releasegroup:"{_lucene(title)}" AND artist:"{_lucene(artist)}"')
        best, best_score = None, 0.0
        for rg in rgs:
            t, c = _similar(rg.get("title", ""), title), _similar(_credit(rg), artist)
            if other_number(rg.get("title", ""), title):
                continue
            if int(rg.get("score", 0)) >= MIN_SCORE and t >= 0.8 and c >= 0.6 and t + c > best_score:
                best, best_score = rg, t + c
        return best

    name = folder.rstrip("/").rpartition("/")[2].replace("_", " ")  # the album's folder name, often "<artist or DJ> - <title>"
    rgs = _search_release_groups(f'releasegroup:"{_lucene(title)}" AND arid:{VARIOUS_MBID}')
    # the folder's words besides the title (and years): who made it
    if not year:
        found = re.search(r"\b(19[5-9]\d|20\d\d)\b", name)  # "Foundations (2021)"
        year = int(found.group(1)) if found else 0
    words = [w for w in re.findall(r"[^\W_]+", re.sub(re.escape(title), " ", name, flags=re.I)) if not w.isdigit()]
    if words:
        rgs += _search_release_groups(f'releasegroup:"{_lucene(title)}" AND artist:({" ".join(w.lower() for w in words[:8])})')
    folder_words = f" {_norm(name)} "
    best, best_score = None, 0.0
    for rg in rgs:
        credits = rg.get("artist-credit", [])
        various = any(a.get("artist", {}).get("id") == VARIOUS_MBID or a.get("name", "").casefold() in VARIOUS for a in credits)
        named = bool(credits) and all(f" {_norm(a.get('name', ''))} " in folder_words for a in credits if _norm(a.get("name", "")))
        if not (various or named) or other_number(rg.get("title", ""), title):
            continue
        t = max(_similar(rg.get("title", ""), title), _similar(rg.get("title", ""), name) if name else 0.0)
        score = t + (0.5 if named else 0.0)  # the artist the folder names beats the many "Various Artists" series volumes
        score += 0.3 if year and rg.get("first-release-date", "")[:4] == str(year) else 0.0  # same title, other year: another compilation
        if int(rg.get("score", 0)) >= MIN_SCORE and t >= 0.8 and score > best_score:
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


def fetch_album_info(title: str, artist: str, folder: str = "", year: int = 0) -> dict:
    """Everything we can find for one album. status: found / not_found."""
    rg = find_release_group(title, artist, folder, year)
    if not rg:
        return {"status": "not_found", "match": MATCH_VERSION}
    detail = http_json(f"{MB}/release-group/{rg['id']}?inc=url-rels+genres&fmt=json")
    info = {
        "status": "found",
        "match": MATCH_VERSION,
        "mbid": rg["id"],
        **_names(rg),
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


def add_names(album_key: str, info: dict) -> dict:
    """The title and the artist for an album looked up before they were kept: one request, remembered. Best effort."""
    try:
        rg = http_json(f"{MB}/release-group/{info['mbid']}?inc=artist-credits&fmt=json", tries=1)
    except (OSError, ValueError) as e:
        print(f"  MusicBrainz names: {e}")
        return info
    with database.lock():
        c = database.conn()
        c.execute(
            "UPDATE u.album_info SET data = json_set(data, '$.title', ?, '$.artist', ?) WHERE album_key = ? AND json_extract(data, '$.mbid') = ?",
            (*_names(rg).values(), album_key, info["mbid"]),
        )
        c.commit()
    return get_info(album_key) or info


def enrich(album_id: int) -> dict | None:
    rows = database.query("SELECT id, key, title, artist, folder, year FROM albums WHERE id = ?", (album_id,))
    if not rows:
        return None
    a = rows[0]
    try:
        before = (get_info(a["key"]) or {}).get("mbid", "")
        info = fetch_album_info(a["title"], a["artist"], a["folder"], a["year"])
        store(a["key"], info)
        if info.get("mbid", "") not in ("", before):
            from server import labels

            labels.request_pass()  # another match has another label
        if before and info.get("mbid", "") != before:
            from server import covers

            covers.forget_auto_musicbrainz(album_id)
    except Exception as e:  # noqa: BLE001 - network or parsing problem: record it, retry later
        old = get_info(a["key"])
        if old and old.get("status") == "found":
            return old  # a failed refresh keeps the editorial found earlier
        store(a["key"], {}, error=str(e) or e.__class__.__name__)
    return get_info(a["key"])


def albums_to_fetch() -> list[int]:
    """Albums never looked up, worth another try, or compilations matched before MATCH_VERSION; most recently added first."""
    now = time.time()
    rows = database.query(
        "SELECT a.id FROM albums a LEFT JOIN u.album_info i ON i.album_key = a.key"
        " WHERE i.album_key IS NULL OR (i.status = 'not_found' AND i.fetched_at < ?) OR (i.status = 'error' AND i.fetched_at < ?)"
        " OR (i.status = 'found' AND (a.artist = '' OR lower(a.artist) IN ('various artists', 'various', 'va'))"
        "     AND COALESCE(json_extract(i.data, '$.match'), 1) < ?)"
        " ORDER BY a.added_at DESC",
        (now - RETRY_NOT_FOUND_DAYS * 86400, now - RETRY_ERROR_DAYS * 86400, MATCH_VERSION),
    )
    from server import scanner

    arriving = scanner.arriving_album_ids()  # still being copied: looked up once complete (the scanner asks for a pass)
    return [r["id"] for r in rows if r["id"] not in arriving]


_again: set[int] = set()  # albums the owner gave another title or artist
_again_lock = threading.Lock()


def look_again(album_id: int) -> None:
    """Look the album up under its new title and artist, in the background, before the others. What was found under the
    old ones stays until then."""
    with _again_lock:
        _again.add(album_id)
    request_pass()


def _look_again_now() -> None:
    from server import discogs

    with _again_lock:
        ids = sorted(_again)
        _again.clear()
    for album_id in ids:
        enrich(album_id)
        discogs.refresh(album_id)


def run_pass() -> int:
    _look_again_now()
    todo = albums_to_fetch()
    _state.update(running=True, done=0, total=len(todo), found=0)
    try:
        for i, album_id in enumerate(todo, 1):
            info = enrich(album_id)
            if info and info.get("status") == "found":
                _state["found"] += 1
            _state["done"] = i
            _look_again_now()  # corrected meanwhile: the owner is looking at it
    finally:
        _state.update(running=False, current="")
    return len(todo)


def request_pass() -> None:
    _trigger.set()


def start_background() -> None:
    """Fetch editorial after each scan (the scanner calls request_pass). Passes are skipped while METADATA_ONLINE is
    off; the setup wizard can turn it on without a restart."""

    def loop():
        while True:
            _trigger.wait()
            _trigger.clear()
            if not config.METADATA_ONLINE:
                continue
            try:
                from server import boxsets, libraries, scanner

                _look_again_now()
                if boxsets.run_pass():  # before the album info: a box set is looked up as one album
                    scanner.rebuild_albums()
                    database.rebuild_search_index()
                    scanner.refresh_art(libraries.roots(), progress=False)
                    print(f"  box sets: {boxsets.state()['found']} found, albums regrouped")
                n = run_pass()
                if n:
                    print(f"  album info: looked up {n} albums, {_state['found']} found")
                from server import covers, discogs, labels

                labels.request_pass()  # a thread of its own: the label of the albums that MusicBrainz knows
                discogs.request_pass()  # a thread of its own: the albums MusicBrainz gave no Discogs link for
                n = covers.run_auto_pass()  # after the info pass: it uses the MusicBrainz matches
                if n:
                    print(f"  covers: looked for {n} albums, {covers.auto_state()['found']} found")
            except Exception as e:  # noqa: BLE001 - keep the worker alive
                print(f"  album info pass failed: {e}")

    threading.Thread(target=loop, name="album-info", daemon=True).start()
