# feat: album editorial from MusicBrainz and Wikipedia, fetched after scans

**Date:** 2026-12-04
**Type:** Feature

## Intent

A good editorial for each album, like Roon shows, stored in our database and gathered automatically after scans.

### Prompts summary

1. Asked for internet metadata about albums like Roon; suggested allmusic.com and Wikipedia.
2. Asked for a good editorial for albums, stored in the database, gathered at scan time.

## Design

- **Sources, all open:**
  1. MusicBrainz finds the album (release group) from artist and title. Titles are cleaned of edition noise
     ("(Japan)", "[Deluxe Edition]", "[FLAC]", "- EP"); a match needs a MusicBrainz score of 90, a similar title, and a
     similar artist (ignored for "Various Artists"). It gives the first release date, the type, genres (most voted first)
     and links: Wikidata, Discogs, AllMusic, published reviews.
  2. Wikidata gives the Wikipedia article in `METADATA_LANG` (default English), else English, else another language
     (fr, de, es, it, ja, nl, pt, sv): a French-only album still gets its article.
  3. Wikipedia's plain-text extract gives the editorial: the introduction plus prose sections (background, recording,
     music, release, reception, legacy...), sub-sections merged; track listings, personnel, charts and references are
     dropped (wax-player has them or does not need them). Capped at 20,000 characters.
- **AllMusic** is not scraped: it has no public API and its terms forbid scraping. When MusicBrainz knows its page,
  the album links to it.
- **Licensing:** Wikipedia text is CC BY-SA 4.0. The album page always shows "Text from Wikipedia, CC BY-SA 4.0" with
  links to the article and the license, and that album data comes from MusicBrainz.
- **When:** a background worker runs after each scan (and at startup through the first scan) and looks up albums never
  looked up, newest first; "not found" is retried after 30 days, network errors after a day. MusicBrainz asks for at
  most one request per second: all MusicBrainz calls share a 1.1 s throttle; 429 / 5xx are retried with a backoff.
  HTTPS only, project User-Agent (no personal details). A first pass over a large library takes about an hour, in the
  background. `METADATA_ONLINE=0` turns it off.
- **Storage:** `u.album_info` in `user.db`, keyed by album key like the other personal data, so it survives rescans and
  a deleted library cache. `GET /api/albums/<id>` includes `info`; `/api/status` reports the pass progress.
- **UI:** "About this album" after the tracklist (the folder path stays last): release date and type, genre chips, the
  introduction, expandable sections, link pills (MusicBrainz, Discogs, AllMusic, reviews, Wikidata), the attribution
  line, and "Refresh info" to look an album up again now.

## Changes

### `server/metadata.py` (new), `server/config.py`, `server/database.py`, `server/scanner.py`, `server/handler.py`, `server.py`
- Lookup, parsing, storage, background worker; `METADATA_ONLINE`, `METADATA_LANG`; `info` in the album API;
  `POST /api/albums/<id>/info/refresh`; progress in `/api/status`; pass requested after each scan.

### `static/js/album.js`, `static/styles.css`
- "About this album" section.

### `tests/test_metadata.py` (new)
- Offline, with canned fake answers: title cleanup, section selection, full lookup with link dedupe, language fallback,
  no-match cases, compilations, HTTPS only, error then retry timing, refresh API, status.

### Docs
- `README.md` (settings), `docs/PLAN.md` (Phase 5), `CLAUDE.md` (code map, backlog).

## Verification

- `python -m unittest discover -s tests`: 39 tests pass; ruff, bandit, `node --check` clean.
- On the real library: 9 of 10 sample albums matched (a DJ-mix folder whose title embeds the DJ name did not);
  articles with Background / Music / Critical reception / Legacy sections; a French-only album got its French article.
  The running server's first pass found 10 of its first 15 albums. The album page renders the section, no console errors.

## Files modified

| File | Change |
|------|--------|
| `server/metadata.py` | New: MusicBrainz, Wikidata, Wikipedia, storage, worker |
| `server/config.py`, `server/database.py`, `server/scanner.py`, `server/handler.py`, `server.py` | Settings, wiring, API |
| `static/js/album.js`, `static/styles.css` | About this album |
| `tests/test_metadata.py` | New offline tests |
| `README.md`, `docs/PLAN.md`, `CLAUDE.md` | Docs |
