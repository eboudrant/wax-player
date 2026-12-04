# feat: search track names

**Date:** 2026-12-04
**Type:** Feature

## Intent

Find a track by name, not only albums: the library filter matched album titles, artists, genres and folders only.

### Prompts summary

1. Asked to be able to search track names too.

## Design

- **SQLite FTS5** (standard library `sqlite3`): a `tracks_fts` index over title, artist, album and album artist,
  external content on the `tracks` table, rebuilt after every scan (0.02 s for 16,000 tracks). The `unicode61` tokenizer
  with `remove_diacritics 2` makes "beyonce" find "Beyoncé"; CJK names match too ("坂本").
- The user's text becomes one quoted prefix term per word, all required: "digi lov" finds "Digital Love", and quotes or
  FTS operators typed by the user are plain words. Results are ranked with bm25, title weighted highest, 50 at most.
- `GET /api/search?q=` returns tracks with their album and cover. Queries take well under 1 ms on the real library.
- **UI:** typing in the library filter (2+ characters) shows a "Tracks" section above the album wall: cover, title,
  artist and album (the album name opens the album), length, and Play next / Add to queue. Clicking a track plays its
  album from that track (`play` accepts a `track_id`). Six results first, "Show all" for the rest. The album wall below
  keeps filtering as before, and says "No album matches" when only tracks match.

## Changes

### `server/database.py`, `server/scanner.py`, `server/handler.py`, `server/player.py`
- FTS5 table, `rebuild_search_index()`, `search_tracks()`; rebuild after scans; `/api/search`; play an album from a track id.

### `static/js/search.js` (new), `static/index.html`, `static/js/library.js`, `static/styles.css`
- Track results above the wall, debounced, newest answer wins; empty album state.

### `tests/test_library.py`, `tests/test_player.py`
- Search: cue-sheet titles, prefixes, all words required, album info, empty and hostile queries; play from a track id.

### `docs/PLAN.md`
- Phase 1 status.

## Verification

- `python -m unittest discover -s tests`: 25 tests pass; ruff, bandit, `node --check` clean.
- On a copy of the real library: "digi lov", "strings of life", "beyonce", "坂本", "riot lagos" all find the right
  tracks in 0.1 to 0.6 ms.

## Files modified

| File | Change |
|------|--------|
| `server/database.py`, `server/scanner.py`, `server/handler.py`, `server/player.py` | Search index, API, play from track |
| `static/js/search.js`, `static/index.html`, `static/js/library.js`, `static/styles.css` | Track results UI |
| `tests/test_library.py`, `tests/test_player.py` | Search tests |
| `docs/PLAN.md` | Status |
