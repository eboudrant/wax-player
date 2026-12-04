# feat: library scanner, SQLite and cover wall UI

**Date:** 2026-12-04
**Type:** Feature

## Intent

First slice of Phase 1 so the library can be seen in a browser: scan the music share, store it in SQLite, make cover
art thumbnails, and show the albums in a cover wall with an album page, in the More'Wax look.

### Prompts summary

1. Asked how to open the web UI; there was none yet. Chose "scanner + cover wall" over a mockup.
2. Asked to use the same language, architecture and libraries as More'Wax (`~/more-wax`).
3. Reported during the work that the More'Wax code is in `~/more-wax`.

## Design

- **Same architecture as More'Wax:** Python standard library only. `server.py` starts a `ThreadingHTTPServer` with a
  `BaseHTTPRequestHandler` in `server/handler.py`; config from environment variables and `data/.env`; `unittest` tests.
  The library uses `sqlite3` (standard library). Tags, durations and cover art come from `ffprobe`/`ffmpeg`
  subprocesses, the way More'Wax already shells out to ffmpeg for images. No mutagen, no Pillow, no aiohttp in the server.
  The Phase 0 tools keep their dependencies as dev-only (`requirements.txt`, `.[tools]` extra).
- **Scanner:** walks `MUSIC_DIR` (skips `@eaDir`, `#recycle`, hidden files), probes new or changed files (mtime + size)
  with 8 parallel ffprobe calls, removes deleted files, then groups albums by folder + album title. Disc subfolders
  (`CD1`, `Disc 2`) merge into their parent album. Album ids are stable across rescans (unique key). Runs at startup,
  every `SCAN_INTERVAL_MIN` minutes and on demand (`POST /api/scan`). During a long first scan, albums and covers are
  published every 1,000 files so the wall fills up progressively.
- **Tags:** ffprobe format tags (case-insensitive keys across FLAC/ID3), then the Phase 0 fallbacks for untagged rips:
  `.cue` sheet (NFC-normalized file names, EAC `....` placeholders ignored), `NN - Artist - Title` file names, folder name.
- **Art:** folder image (`folder`/`cover`/`front` first, else the largest image of any name), else the first embedded
  picture, else none. ffmpeg writes 300 and 800 px JPEGs named by content hash (`/art/<hash>-<size>.jpg`), served with
  `immutable` caching. Renderers cache art by URL, so a changed image gets a new URL.
- **Media:** `/media/<track_id>.<ext>` with Range (206, suffix ranges, 416), correct MIME and DLNA headers, ready for
  the Phase 2 player engine.
- **UI:** copied from More'Wax, not imported: Tailwind tokens, fonts, header, bottom nav, `modal.js`, card and wall-card
  markup and CSS. Library view with filter, sort (artist, recent, title, year) and grid/wall toggle; album detail modal
  with cover, chips (year, format, tracks, length, genre), tracklist with disc headers and per-track artists on
  compilations, prev/next paging (buttons and arrow keys), `#album/<id>` deep links; scan progress in the header.

## Changes

### `server.py`, `server/` (new)
- `config.py`, `database.py` (schema, queries), `tags.py`, `art.py`, `scanner.py`, `handler.py`.

### `static/` (new)
- `index.html`, `styles.css`, `logo.svg`, `js/` (`helpers`, `api`, `modal`, `library`, `album`, `router`, `init`).

### `tests/test_tags.py`, `tests/test_library.py` (new)
- Tag parsing and fallbacks (cue, NFD names, EAC placeholders, disc folders); end-to-end scan of a generated library
  with ffmpeg, then the HTTP API: albums, detail, art caching, media Range and DLNA headers, 404 and path traversal,
  incremental rescan.

### Packaging and docs
- `Dockerfile`: `python:3.14-slim` + ffmpeg, runs `server.py` as a non-root user, healthcheck on `/api/status`.
- `docker-compose.synology.yml`: long-running `wax-player` service (host network, music read-only, `/data`).
- `pyproject.toml`: no server dependencies, `tools` extra, pytest `pythonpath`. `requirements.txt`: tools only.
- `.claude/launch.json`: local preview of the server. Code passes the More'Wax checks: ruff format, bandit (SQL built
  only from constant column names is marked `nosec B608`; the SHA-1 for art file names uses `usedforsecurity=False`).
- `CLAUDE.md`, `docs/PLAN.md`, `README.md`: stack decision (More'Wax architecture), Phase 1 status, how to run.

## Verification

- `python -m unittest discover -s tests`: 18 tests pass (tags, library + HTTP API, Phase 0 spike vs fake renderer);
  `ruff check .`, `ruff format --check .`, `bandit -r server/ server.py -ll --skip B104` and `node --check` clean.
- Real share from the Mac Mini over SMB: 16,244 tracks, 1,338 albums, 1,070 with a cover (126 MB of thumbnails).
  Formats: FLAC 16/44.1 (723 albums), MP3 (412), AIFF and FLAC hi-res, 23 mixed. A rescan with no changes takes
  44 s (folder walk over SMB, no file read). Cover wall, sorting, filter and album pages (multi-disc, compilations)
  checked in the browser, no console errors.
- Albums without any cover (no image file, nothing embedded) show the vinyl placeholder, for example Abd al Malik, Gibraltar.

## Files modified

| File | Change |
|------|--------|
| `server.py`, `server/*.py` | New stdlib server: scanner, SQLite, art, HTTP API, media |
| `static/*` | New UI in the More'Wax look |
| `tests/test_tags.py`, `tests/test_library.py` | New unittest suites |
| `Dockerfile`, `docker-compose.synology.yml` | Image and NAS service run the server |
| `pyproject.toml`, `requirements.txt` | No server dependencies; tools-only requirements |
| `.claude/launch.json` | Local preview config |
| `CLAUDE.md`, `docs/PLAN.md`, `README.md` | Stack decision, Phase 1 status, how to run |
