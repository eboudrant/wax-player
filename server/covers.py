"""
wax-player: choose an album cover, one album at a time, on demand
Candidates come from the album's own files (folder images, the embedded picture) and from open sources:
  - MusicBrainz / Cover Art Archive: the front of every release of the album's release group (CC0 data, free images);
  - Apple (iTunes Search API) and Deezer (public search API): no key needed;
  - Discogs (server/discogs.py), once the owner gave a token: in the picker, and for an album where the automatic search found nothing at
    the others (discogs.run_cover_pass). Last, as its pictures are often scans.
The owner can also send a picture of their own (upload): only the thumbnails made from it are kept.
The browser never talks to those sites: thumbnails go through /api/covers/image, which only fetches from known image
hosts. A chosen cover is stored as thumbnails like any other art (data/art/<hash>-<size>.jpg) and remembered in user.db
(u.album_covers, keyed by album key), so it survives rescans and wins over the art found in the files.
"""

from __future__ import annotations

import os
import tempfile
import threading
import time
import urllib.parse
import urllib.request
from pathlib import Path

from server import art, config, database, discogs, libraries, metadata

COVERS_SCHEMA = """
CREATE TABLE IF NOT EXISTS u.album_covers (
    album_key TEXT PRIMARY KEY,
    digest    TEXT NOT NULL,              -- art hash of the chosen image; '' = keep the files' art (or none)
    source    TEXT NOT NULL,              -- files / musicbrainz / apple / deezer / discogs / upload
    url       TEXT NOT NULL DEFAULT '',   -- where it was downloaded from
    chosen_at REAL NOT NULL,
    auto      INTEGER NOT NULL DEFAULT 0  -- 1: picked by the automatic pass, not by the owner
);
"""

SOURCES = ("files", "musicbrainz", "apple", "deezer", "discogs")
MAX_IMAGE_BYTES = 15 * 1024 * 1024
MAX_PER_SOURCE = 24
# image hosts the server may fetch from (https only): the sources above and their CDNs
IMAGE_HOSTS = ("coverartarchive.org", "archive.org", "mzstatic.com", "dzcdn.net", "i.discogs.com")


# a picture of the owner's: its content type, how such a file starts, and the one ffmpeg format it may be read as
UPLOADS = {
    "image/jpeg": (lambda d: d.startswith(b"\xff\xd8\xff"), "jpeg_pipe"),
    "image/png": (lambda d: d.startswith(b"\x89PNG\r\n\x1a\n"), "png_pipe"),
    "image/webp": (lambda d: d[:4] == b"RIFF" and d[8:12] == b"WEBP", "webp_pipe"),
}
MAX_PIXELS = 60_000_000


def picture_type(data: bytes) -> tuple[str, str]:
    """(content type, ffmpeg format) of a picture, by how it starts and not by what its sender says; ('', '') for anything else.
    An SVG is a document that can hold scripts: not a picture here."""
    for ctype, (starts, fmt) in UPLOADS.items():
        if starts(data):
            return ctype, fmt
    return ("image/gif", "gif") if data.startswith((b"GIF87a", b"GIF89a")) else ("", "")


class CoverError(ValueError):
    pass


def allowed_image_url(url: str) -> bool:
    try:
        u = urllib.parse.urlparse(url)
    except ValueError:
        return False
    host = (u.hostname or "").lower()
    return u.scheme == "https" and any(host == h or host.endswith("." + h) for h in IMAGE_HOSTS)


def fetch_image(url: str) -> tuple[str, bytes]:
    """Download an image from an allowed host: (content type, bytes). Raises CoverError."""
    if not allowed_image_url(url):
        raise CoverError("not an image source Wax Player knows")
    req = urllib.request.Request(url, headers={"User-Agent": metadata.USER_AGENT})
    try:
        with urllib.request.urlopen(req, timeout=20) as r:  # nosec B310 - https and known hosts only, checked above
            if not allowed_image_url(r.geturl()):
                raise CoverError("redirected to an unknown host")
            ctype = r.headers.get("Content-Type", "")
            data = r.read(MAX_IMAGE_BYTES + 1)
    except OSError as e:
        raise CoverError(f"download failed: {e}") from e
    kind = picture_type(data)[0]
    if not ctype.startswith("image/") or not kind or len(data) > MAX_IMAGE_BYTES:
        raise CoverError("not an image, or too big")
    return kind, data


# ── candidates ────────────────────────────────────────────


def _album(album_id: int) -> dict:
    rows = database.query("SELECT id, key, title, artist, folder, art_hash FROM albums WHERE id = ?", (album_id,))
    if not rows:
        raise KeyError("album not found")
    return rows[0]


def _from_files(album: dict) -> list[dict]:
    """Every image in the album folder, then the first track's embedded picture, as thumbnails we already serve."""
    libs = libraries.roots()
    sources = []
    folder = libraries.real(album["folder"], libs)
    if folder is not None:
        try:
            images = sorted(
                p for p in folder.iterdir() if p.suffix.lower() in config.IMAGE_EXTENSIONS and not libraries.hidden(p.name) and libraries.readable(p.name)
            )
        except OSError:
            images = []
        sources += [(p, p.name) for p in images[:MAX_PER_SOURCE]]
    rows = database.query("SELECT path FROM tracks WHERE album_id=? AND has_art=1 ORDER BY album_disc, COALESCE(set_no, track_no) LIMIT 1", (album["id"],))
    if rows and (track := libraries.real(rows[0]["path"], libs)):
        sources.append((track, "Embedded in the tracks"))
    out, seen = [], set()
    for r in database.query("SELECT name, title, art_hash FROM set_discs WHERE album_key = ? ORDER BY position", (album["key"],)):
        if r["art_hash"] and r["art_hash"] not in seen:  # a set the owner made: its discs' covers first
            seen.add(r["art_hash"])
            out.append({"source": "files", "label": r["name"] or r["title"], "detail": "", "digest": r["art_hash"], "thumb": f"/art/{r['art_hash']}-300.jpg"})
    for path, label in sources:
        digest = art.make_thumbnails(path)
        if digest and digest not in seen:
            seen.add(digest)
            out.append({"source": "files", "label": label, "detail": "", "digest": digest, "thumb": f"/art/{digest}-300.jpg"})
    return out


def _musicbrainz(album: dict, query: str) -> list[dict]:
    mbid = ""
    if not query:
        info = metadata.get_info(album["key"]) or {}
        mbid = info.get("mbid", "")
    if not mbid:
        artist, _, title = query.partition(" - ") if " - " in query else (album["artist"], "", query or album["title"])
        rg = metadata.find_release_group(title, artist, album.get("folder", "") if not query else "")
        mbid = rg["id"] if rg else ""
    if not mbid:
        return []
    params = urllib.parse.urlencode({"release-group": mbid, "inc": "media", "fmt": "json", "limit": 100})
    data = metadata.http_json(f"{metadata.MB}/release?{params}")
    out = []
    for rel in data.get("releases", []):
        if not rel.get("cover-art-archive", {}).get("front"):
            continue
        formats = sorted({m.get("format") or "" for m in rel.get("media", [])} - {""})
        detail = " · ".join(x for x in (rel.get("date", "")[:4], rel.get("country", ""), ", ".join(formats)) if x)
        base = f"https://coverartarchive.org/release/{rel['id']}"
        out.append({"source": "musicbrainz", "label": rel.get("title", ""), "detail": detail, "thumb": f"{base}/front-250", "url": f"{base}/front-1200"})
        if len(out) >= MAX_PER_SOURCE:
            break
    return out


def _apple(album: dict, query: str) -> list[dict]:
    term = query or f"{album['artist']} {album['title']}"
    params = urllib.parse.urlencode({"term": term, "entity": "album", "limit": MAX_PER_SOURCE, "media": "music"})
    data = metadata.http_json(f"https://itunes.apple.com/search?{params}")
    out = []
    for r in data.get("results", []):
        art100 = r.get("artworkUrl100", "")
        if "100x100" not in art100:
            continue
        detail = " · ".join(x for x in (r.get("artistName", ""), (r.get("releaseDate") or "")[:4]) if x)
        out.append(
            {
                "source": "apple",
                "label": r.get("collectionName", ""),
                "artist": r.get("artistName", ""),
                "detail": detail,
                "thumb": art100.replace("100x100", "300x300"),
                "url": art100.replace("100x100", "1200x1200"),
            }
        )
    return out


def _deezer(album: dict, query: str) -> list[dict]:
    q = query or f'artist:"{album["artist"]}" album:"{metadata.clean_title(album["title"])}"'
    data = metadata.http_json(f"https://api.deezer.com/search/album?{urllib.parse.urlencode({'q': q, 'limit': MAX_PER_SOURCE})}")
    if not data.get("data") and not query:  # the strict search finds nothing: try plain words
        q = f"{album['artist']} {metadata.clean_title(album['title'])}"
        data = metadata.http_json(f"https://api.deezer.com/search/album?{urllib.parse.urlencode({'q': q, 'limit': MAX_PER_SOURCE})}")
    out = []
    for r in data.get("data", []):
        if not r.get("cover_xl"):
            continue
        out.append(
            {
                "source": "deezer",
                "label": r.get("title", ""),
                "artist": (r.get("artist") or {}).get("name", ""),
                "detail": (r.get("artist") or {}).get("name", ""),
                "thumb": r.get("cover_medium") or r["cover_xl"],
                "url": r["cover_xl"],
            }
        )
    return out


def _discogs(album: dict, query: str) -> list[dict]:
    return discogs.covers(album, query, MAX_PER_SOURCE) if discogs.enabled() else []


def candidates(album_id: int, source: str, query: str = "") -> list[dict]:
    """Covers one source offers for an album. query replaces the album's artist and title in online searches."""
    album = _album(album_id)
    query = " ".join(query.split())[:200]
    if source == "files":
        return _from_files(album)
    if not config.METADATA_ONLINE:
        return []
    fn = {"musicbrainz": _musicbrainz, "apple": _apple, "deezer": _deezer, "discogs": _discogs}.get(source)
    if fn is None:
        raise CoverError(f"unknown source: {source}")
    return fn(album, query)


# ── choose / reset ────────────────────────────────────────


def chosen(album_key: str) -> dict | None:
    rows = database.query("SELECT digest, source, url, chosen_at, auto FROM u.album_covers WHERE album_key = ? AND digest != ''", (album_key,))
    return rows[0] if rows else None


def chosen_digests() -> dict[str, tuple[str, bool]]:
    """album key -> (digest, picked automatically)"""
    rows = database.query("SELECT album_key, digest, auto FROM u.album_covers WHERE digest != ''")
    return {r["album_key"]: (r["digest"], bool(r["auto"])) for r in rows}


def forget_auto(album_key: str) -> None:
    """The files have art now: an automatic pick gives way to it."""
    with database.lock():
        c = database.conn()
        c.execute("DELETE FROM u.album_covers WHERE album_key = ? AND auto = 1", (album_key,))
        c.commit()


def thumbnails_of(data: bytes, fmt: str, most: int = 0) -> str:
    """Make the thumbnails of an image held in memory; returns its hash, '' when it cannot be read."""
    fd, tmp = tempfile.mkstemp(suffix=".img", dir=config.ART_DIR)
    try:
        with os.fdopen(fd, "wb") as f:
            f.write(data)
        return art.make_thumbnails(Path(tmp), fmt, most or MAX_PIXELS) if fmt else ""
    finally:
        os.unlink(tmp)


def _apply(album: dict, digest: str, source: str, url: str = "", auto: bool = False) -> str:
    with database.lock():
        if not _store(album["key"], digest, source, url, auto):
            return ""
        c = database.conn()
        c.execute("UPDATE albums SET art_hash = ? WHERE id = ?", (digest, album["id"]))
        c.commit()
    return digest


def upload(album_id: int, ctype: str, data: bytes) -> str:
    """Make a picture of the owner's the album's cover. The picture itself is not kept, only JPEG thumbnails made from
    it, without what a camera writes in a file (the place, the time)."""
    album = _album(album_id)
    starts, fmt = UPLOADS.get(ctype.partition(";")[0].strip().lower(), (None, ""))
    if len(data) > MAX_IMAGE_BYTES:
        raise CoverError("the picture is too big: 15 MB at most")
    if starts is None or not starts(data):
        raise CoverError("use a JPEG, PNG or WebP picture")
    digest = thumbnails_of(data, fmt)
    if not digest:
        raise CoverError("this picture could not be read")
    return _apply(album, digest, "upload")


def forget_not_found(album_key: str) -> None:
    """The album has another name: the automatic pass looks for a cover again if it had found none."""
    with database.lock():
        c = database.conn()
        c.execute("DELETE FROM u.album_covers WHERE album_key = ? AND source = 'none'", (album_key,))
        c.commit()


def choose(album_id: int, url: str = "", digest: str = "", source: str = "", auto: bool = False) -> str:
    """Make an image the album's cover: an online one (url) or one of its files (digest of a thumbnail made earlier)."""
    album = _album(album_id)
    if digest:
        if not art.art_path(f"{digest}-{max(config.ART_SIZES)}.jpg"):
            raise CoverError("unknown image")
        source = "files"
    elif url:
        if url.startswith("discogs:"):  # a pressing: Discogs gives its full image one at a time
            try:
                url = discogs.image_of(url)
            except discogs.DiscogsError as e:
                raise CoverError(str(e)) from e
        _, data = fetch_image(url)
        digest = thumbnails_of(data, picture_type(data)[1])
        if not digest:
            raise CoverError("could not read the image")
        source = source if source in SOURCES else "online"
    else:
        raise CoverError("nothing to choose")
    return _apply(album, digest, source, url, auto)


def _store(album_key: str, digest: str, source: str, url: str = "", auto: bool = False) -> bool:
    """False: the automatic pass (`auto`), and the owner has chosen meanwhile. Theirs stays. Two threads look for covers: that nothing was found takes no
    cover away, and what Discogs has is only for an album that still has none."""
    with database.lock():
        c = database.conn()
        if auto and _owner_chose(album_key):
            return False
        if auto and source in ("none", "discogs"):
            row = c.execute("SELECT source FROM u.album_covers WHERE album_key = ?", (album_key,)).fetchone()
            if row and row[0] != "none" or source == "discogs" and not row:
                return False
            if source == "discogs" and not c.execute("SELECT 1 FROM albums WHERE key = ? AND art_hash = ''", (album_key,)).fetchone():
                return False
        c.execute(
            "INSERT INTO u.album_covers (album_key, digest, source, url, chosen_at, auto) VALUES (?, ?, ?, ?, ?, ?)"
            " ON CONFLICT(album_key) DO UPDATE SET digest = excluded.digest, source = excluded.source, url = excluded.url,"
            " chosen_at = excluded.chosen_at, auto = excluded.auto",
            (album_key, digest, source, url, time.time(), int(auto)),
        )
        c.commit()
    return True


def _owner_chose(album_key: str) -> bool:
    """A cover, or the files' own (reset)."""
    return bool(database.query("SELECT 1 FROM u.album_covers WHERE album_key = ? AND auto = 0", (album_key,)))


def forget_auto_musicbrainz(album_id: int) -> None:
    """The album was matched to another MusicBrainz release: a cover picked automatically from the old one goes, and
    the automatic pass looks again. A cover the owner chose stays."""
    album = _album(album_id)
    c = chosen(album["key"])
    if not c or not c["auto"] or c["source"] != "musicbrainz":
        return
    from server import scanner

    forget_auto(album["key"])
    with database.lock():
        database.conn().execute("UPDATE albums SET art_src = '', art_src_mtime = 0 WHERE id = ?", (album_id,))
        database.conn().commit()
    scanner.refresh_album_art(album_id)


def reset(album_id: int) -> str:
    """Forget the chosen cover: back to the art found in the files (or none), and no automatic pick later."""
    album = _album(album_id)
    from server import scanner

    _store(album["key"], "", "files")  # remembered, so the automatic pass does not pick one again
    with database.lock():
        c = database.conn()
        c.execute("UPDATE albums SET art_src = '', art_src_mtime = 0 WHERE id = ?", (album_id,))
        c.commit()
    return scanner.refresh_album_art(album_id)


# ── automatic pick for albums without a cover ─────────────

RETRY_NOT_FOUND_DAYS = 30
_auto_state = {"running": False, "done": 0, "total": 0, "found": 0}


def auto_state() -> dict:
    return dict(_auto_state)


def _matches(c: dict, album: dict) -> bool:
    title = metadata.clean_title(album["title"])
    if metadata._similar(metadata.clean_title(c.get("label", "")), title) < 0.8 or not metadata.same_numbers(c.get("label", ""), album["title"]):
        return False
    various = album["artist"].casefold() in ("", "various artists", "various", "va")
    return various or metadata._similar(c.get("artist", ""), album["artist"]) >= 0.6


def _sure(search, album: dict, failed: list) -> str:
    """The first cover of that place that surely belongs to the album; '' also when it does not answer, noted in `failed`."""
    try:
        return next((c["url"] for c in search(album, "") if _matches(c, album)), "")
    except Exception as e:  # noqa: BLE001 - the next place is asked all the same
        failed.append(e)
        return ""


def auto_candidates(album: dict, failed: list):
    """Covers that surely belong to the album, in the owner's order: Apple, then MusicBrainz, then Deezer. (source, url)"""
    if url := _sure(_apple, album, failed):
        yield "apple", url
    info = metadata.get_info(album["key"]) or {}
    if info.get("mbid"):  # matched on MusicBrainz by the album info pass: its release group's front cover
        yield "musicbrainz", f"https://coverartarchive.org/release-group/{info['mbid']}/front-1200"
    if url := _sure(_deezer, album, failed):
        yield "deezer", url


def auto_pick(album: dict) -> str:
    """Give the album the first sure cover; returns its source, or '' when none was found. When a place did not answer and no other had one,
    its error: the album is tried again."""
    failed: list[Exception] = []
    for source, url in auto_candidates(album, failed):
        try:
            return source if choose(album["id"], url=url, source=source, auto=True) else ""
        except CoverError:
            continue  # no front image for that release group, or a broken link: next source
    if failed:
        raise failed[0]
    return ""


_retry = threading.Event()  # set by a manual re-sync: look again for albums where nothing was found


def request_retry() -> None:
    """The next automatic pass also tries albums where nothing was found before (a re-sync asked by the owner)."""
    _retry.set()


def albums_without_cover(retry: bool = False) -> list[dict]:
    """No art in the files, never picked (or nothing found a while ago, or at all with `retry`); newest first.
    A cover the owner removed ("Use my files" with none there) is never looked for again. An album still being copied
    waits: its folder image may come after its tracks (the scanner asks for a pass once it is complete)."""
    from server import scanner

    since = time.time() if retry else time.time() - RETRY_NOT_FOUND_DAYS * 86400
    arriving = scanner.arriving_album_ids()
    rows = database.query(
        "SELECT a.id, a.key, a.title, a.artist, a.folder, a.art_hash FROM albums a LEFT JOIN u.album_covers c ON c.album_key = a.key"
        " WHERE a.art_hash = '' AND (c.album_key IS NULL OR (c.source = 'none' AND c.chosen_at <= ?)) ORDER BY a.added_at DESC",
        (since,),
    )
    return [r for r in rows if r["id"] not in arriving]


def not_found() -> list[dict]:
    """Albums that the automatic search was through with, and found nothing: what is left for Discogs."""
    return database.query(
        "SELECT a.id, a.key, a.title, a.artist FROM albums a JOIN u.album_covers c ON c.album_key = a.key"
        " WHERE a.art_hash = '' AND c.source = 'none' AND c.auto = 1 ORDER BY a.added_at DESC"
    )


def run_auto_pass() -> int:
    """Give a cover to every album that has none, when one surely matches. Runs after the album info pass."""
    if not config.METADATA_ONLINE:
        return 0
    from server import scanner

    retry = _retry.is_set()
    _retry.clear()
    todo = albums_without_cover(retry)
    _auto_state.update(running=True, done=0, total=len(todo), found=0)
    try:
        for i, album in enumerate(todo, 1):
            if _owner_chose(album["key"]):  # since the list was made: the pass can take an hour
                _auto_state["done"] = i
                continue
            try:
                if auto_pick(album):
                    _auto_state["found"] += 1
                    scanner.albums_changed()  # open pages show it on the wall
                else:
                    _store(album["key"], "", "none", auto=True)
            except Exception as e:  # noqa: BLE001 - a source down: try this album again next pass
                print(f"  cover for {album['title']!r}: {e}")
            _auto_state["done"] = i
            time.sleep(1)  # be gentle with Apple and Deezer
    finally:
        _auto_state["running"] = False
    return len(todo)
