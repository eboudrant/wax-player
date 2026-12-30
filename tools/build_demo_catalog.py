#!/usr/bin/env python3
"""
Resolve demo/albums.txt on MusicBrainz into demo/catalog.js, the demo site's collection.

For each "Genre | Artist | Album" line: the release group (title, artist, first release date, tags), then one of its
official releases that has a front cover on the Cover Art Archive (earliest CD or digital release first), then that
release's track list. MusicBrainz data is CC0; covers are not downloaded: the demo shows them from the Cover Art
Archive by release id, and by `cover`, the number of the picture there, asked for once: the archive takes seconds to say it.
Polite: one request a second with the project User-Agent; a cover's number every two seconds.

Run: python3 tools/build_demo_catalog.py [--only N] [--fresh]   (about 20 minutes for 400 albums)
Incremental: albums already in demo/catalog.js are kept (matched by their albums.txt line), so running it again only
looks up new lines and the ones that failed (MusicBrainz refuses bursts now and then).
"""

from __future__ import annotations

import argparse
import json
import re
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
from difflib import SequenceMatcher
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
LIST = ROOT / "demo" / "albums.txt"
OUT = ROOT / "demo" / "catalog.js"
API = "https://musicbrainz.org/ws/2/"
USER_AGENT = "wax-player-demo-catalog/1.0 (+https://github.com/eboudrant/wax-player)"
_last = 0.0


def get(path: str, **params) -> dict:
    global _last
    params["fmt"] = "json"
    url = API + path + "?" + urllib.parse.urlencode(params)
    for attempt in range(8):
        wait = 1.1 - (time.time() - _last)
        if wait > 0:
            time.sleep(wait)
        _last = time.time()
        try:
            req = urllib.request.Request(url, headers={"User-Agent": USER_AGENT, "Accept": "application/json"})
            with urllib.request.urlopen(req, timeout=30) as r:  # nosec B310 - fixed https host
                return json.load(r)
        except urllib.error.HTTPError as e:
            if e.code == 404:
                return {}
            if e.code not in (429, 500, 502, 503, 504):
                raise
        except (urllib.error.URLError, TimeoutError, ConnectionError):
            pass
        time.sleep(2 + 2 * attempt)  # MusicBrainz refuses some requests when busy: retry soon, still at most 1 a second
    raise RuntimeError(f"MusicBrainz keeps failing for {url}")


class _Stay(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *a, **k):
        return None


_left_alone = False  # the archive asked for it: no more questions in this run


def cover_number(release: str) -> str | None:
    """The number of the front cover on the Cover Art Archive: where it leads to is read, the picture is not fetched. "": it has none.
    None: not known, a later run asks again."""
    global _left_alone
    if _left_alone:
        return None
    time.sleep(2)
    try:
        url = f"https://coverartarchive.org/release/{release}/front-250"
        req = urllib.request.Request(url, method="HEAD", headers={"User-Agent": "wax-player-demo-catalog/1.0"})
        urllib.request.build_opener(_Stay).open(req, timeout=40).close()  # nosec B310 - fixed https host
    except urllib.error.HTTPError as e:
        if e.code in (429, 503):
            _left_alone = True
            print("  the Cover Art Archive asks to be left alone: the other covers another day", file=sys.stderr)
        m = re.fullmatch(rf"https?://archive\.org/download/mbid-{release}/mbid-{release}-(\d+)_thumb250\.jpg", e.headers.get("Location") or "")
        return m[1] if m else "" if e.code == 404 else None
    except (urllib.error.URLError, TimeoutError, ConnectionError):
        pass
    return None


def with_cover(a: dict) -> dict:
    """The album with the number of its cover, once that is known."""
    n = a["cover"] if "cover" in a else cover_number(a["release"])
    return a if n is None else {**a, "cover": n}


def norm(s: str) -> str:
    return re.sub(r"[^\w]+", " ", s.casefold()).strip()


def similar(a: str, b: str) -> float:
    return SequenceMatcher(None, norm(a), norm(b)).ratio()


def quote(s: str) -> str:
    return '"' + s.replace("\\", "\\\\").replace('"', '\\"') + '"'


def credit(ac: list) -> str:
    return "".join(c.get("name", "") + c.get("joinphrase", "") for c in ac or [])


def artist_match(ac: list, artist: str) -> float:
    """How well the credit names the artist: the whole credit, or one of its names (classical albums credit
    "composer; performer"), or the artist written inside the credit."""
    names = [c.get("name", "") for c in ac or []] + [c.get("artist", {}).get("name", "") for c in ac or []]
    full = credit(ac)
    best = max([similar(full, artist)] + [similar(n, artist) for n in names if n])
    return 1.0 if norm(artist) and norm(artist) in norm(full) else best


def title_match(found: str, title: str) -> float:
    """Title similarity; "Bach: The Goldberg Variations" also matches "Goldberg Variations"."""
    short = title.split(":", 1)[1] if ":" in title else title
    return max(similar(found, title), similar(found, short), similar(found.split(":", 1)[-1], short))


def find_groups(artist: str, title: str) -> list[dict]:
    """Release groups that may be the album, best first (an album over a single of the same name; duplicates and
    groups without releases happen, so the caller tries the next one)."""
    scored: dict[str, tuple[float, dict]] = {}
    for q in (f"releasegroup:{quote(title)} AND artist:{quote(artist)}", f"releasegroup:{quote(title)}"):
        for rg in get("release-group/", query=q, limit=10).get("release-groups", []):
            who = artist_match(rg.get("artist-credit"), artist)
            if who < 0.7:
                continue  # another artist's album of the same name
            score = title_match(rg.get("title", ""), title) + who
            if rg.get("primary-type") == "Album":
                score += 0.2
            elif rg.get("primary-type") in ("Single", "EP"):
                score -= 0.4
            if "Compilation" in rg.get("secondary-types", []) and "compil" not in title.lower():
                score -= 0.3
            if score >= 1.4 and score > scored.get(rg["id"], (0, None))[0]:
                scored[rg["id"]] = (score, rg)
        if any(sc >= 1.6 for sc, _ in scored.values()):
            break
    return [rg for _, rg in sorted(scored.values(), key=lambda x: -x[0])][:4]


def pick_release(rg_id: str) -> dict | None:
    releases = get("release", **{"release-group": rg_id, "status": "official", "inc": "media", "limit": 100}).get("releases", [])

    def count(r):
        return sum(m.get("track-count", 0) for m in r.get("media", []))

    # the usual track list: the most common track count (deluxe and anniversary editions add discs and bonus tracks)
    counts = [count(r) for r in releases if count(r)]
    usual = max(set(counts), key=counts.count) if counts else 0
    extra = re.compile(r"deluxe|anniversary|remaster|edition|expanded|bonus|box|super|mix", re.I)

    def rank(r):
        formats = {m.get("format") or "" for m in r.get("media", [])}
        cd = bool(formats & {"CD", "Digital Media", "Enhanced CD", "HDCD", "SACD", "Hybrid SACD"})
        special = bool(extra.search(f"{r.get('disambiguation', '')} {r.get('title', '')}"))
        return (count(r) > 40, count(r) != usual, special, not cd, r.get("date") or "9999", r.get("country") not in ("XW", "US", "GB", "XE"))

    with_art = [r for r in releases if r.get("cover-art-archive", {}).get("front")]
    return sorted(with_art, key=rank)[0] if with_art else None


def discogs_page(rg_id: str) -> str:
    """The album's page on Discogs, as MusicBrainz links it: "master/<id>" or "release/<id>", "" when it has none."""
    urls = [r.get("url", {}).get("resource", "") for r in get(f"release-group/{rg_id}", inc="url-rels").get("relations", []) if r.get("type") == "discogs"]
    found = [m.group(1) for u in urls if (m := re.search(r"discogs\.com/((?:master|release)/\d+)", u))]
    return found[0] if found else ""


def resolve(genre: str, artist: str, title: str) -> dict | None:
    for rg in find_groups(artist, title):
        rel = pick_release(rg["id"])
        if rel:
            break
    else:
        return None
    full = get(f"release/{rel['id']}", inc="recordings")
    media = full.get("media", [])
    tracks = []
    for disc, m in enumerate(media, 1):
        for t in m.get("tracks", []):
            secs = round((t.get("length") or 0) / 1000) or 240
            tracks.append([t.get("title", ""), secs, disc if len(media) > 1 else 0])
    if not tracks:
        return None
    tags = sorted(rg.get("tags", []), key=lambda t: -t.get("count", 0))
    date = rg.get("first-release-date", "") or full.get("date", "")
    return {
        "q": f"{artist} | {title}",  # the albums.txt line, so a later run keeps this entry
        "genre": genre,
        "artist": credit(rg.get("artist-credit")) or artist,
        "title": rg.get("title", title),
        "date": date,
        "rg": rg["id"],
        "release": rel["id"],
        "discogs": discogs_page(rg["id"]),
        "tags": [t["name"] for t in tags[:4]],
        "tracks": tracks,
    }


def load_existing() -> list[dict]:
    if not OUT.exists():
        return []
    text = OUT.read_text()
    start, end = text.find("const WAX_CATALOG = ["), text.rfind("];")
    return json.loads(text[start + len("const WAX_CATALOG = ") : end + 1]) if start >= 0 else []


def write(albums: list[dict]) -> None:
    body = ",\n".join(json.dumps(a, ensure_ascii=False, separators=(",", ":")) for a in albums)
    OUT.write_text(
        "// Generated by tools/build_demo_catalog.py from demo/albums.txt: do not edit by hand.\n"
        "// Album data from MusicBrainz (CC0, https://musicbrainz.org). Covers are not included: the demo shows them\n"
        "// from the Cover Art Archive (https://coverartarchive.org) by release id.\n"
        "(function (root) {\n"
        f"const WAX_CATALOG = [\n{body}\n];\n"
        "if (typeof module !== 'undefined' && module.exports) module.exports = WAX_CATALOG;\n"
        "else root.WaxCatalog = WAX_CATALOG;\n"
        "})(typeof self !== 'undefined' ? self : this);\n"
    )


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--only", type=int, default=0, help="resolve only the first N albums (to try the script)")
    ap.add_argument("--fresh", action="store_true", help="look every album up again")
    args = ap.parse_args()
    known = {} if args.fresh else {a.get("q"): a for a in load_existing()}
    lines = [ln for ln in LIST.read_text().splitlines() if ln.strip() and not ln.startswith("#")]
    if args.only:
        lines = lines[: args.only]
    albums, missing = [], []
    for i, ln in enumerate(lines, 1):
        genre, artist, title = (p.strip() for p in ln.split("|"))
        if f"{artist} | {title}" in known:
            a = {**known[f"{artist} | {title}"], "genre": genre}
            if "discogs" not in a:  # added to the catalog later
                a["discogs"] = discogs_page(a["rg"])
            albums.append(with_cover(a))
            continue
        try:
            a = resolve(genre, artist, title)
        except RuntimeError as e:
            print(f"  {e}", file=sys.stderr)
            a = None
        if a:
            albums.append(with_cover(a))
            if len(albums) % 10 == 0:
                write(albums)  # progress survives an interruption: the next run skips these
            print(f"[{i}/{len(lines)}] {a['artist']} - {a['title']} ({a['date'][:4]}, {len(a['tracks'])} tracks)", flush=True)
        else:
            missing.append(ln)
            print(f"[{i}/{len(lines)}] NOT FOUND: {ln}", flush=True)
    write(albums)
    print(f"\n{len(albums)} albums written to {OUT.relative_to(ROOT)}; {len(missing)} not found:")
    for ln in missing:
        print(f"  {ln}")


if __name__ == "__main__":
    main()
