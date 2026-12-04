# feat: album tags, likes, and play statistics

**Date:** 2026-12-04
**Type:** Feature

## Intent

Make the library personal: tag albums, like albums and tracks, and see what gets played.

### Prompts summary

1. Asked for a tag system at the album level, for likes, and for statistics on play counts.
2. Chose: likes on tracks and albums; free tags typed by hand with autocomplete; a play counts after half the track or
   4 minutes (the Last.fm rule); statistics on a Stats page.

## Design

- **Separate store.** `library.db` is a cache of the music files (deleting it only costs a rescan). The owner's data
  goes to `data/user.db`, attached to the same SQLite connection as schema `u` so queries join both. Rows are keyed by
  album key (folder + album title) and track path, never by internal ids, so they survive rescans and a deleted cache.
- **Tags:** free text, trimmed, case-insensitive duplicates dropped, 30 per album at most. The album page has a tag
  field with autocomplete from tags already used; tags show as chips with a remove button. `GET /api/tags` lists them
  with album counts.
- **Likes:** a heart on the album page, on every track row, on search results and in the now-playing bar. All hearts for
  the same item update together. `POST /api/like`.
- **Library filters:** a chip row under the search box: Liked (liked albums, plus a "Liked tracks" list with Play all)
  and one chip per tag (with its count). The text filter also matches tags.
- **Plays:** the player measures the time each queue entry actually plays (poll to poll, capped, so a stalled poll does
  not count) and records one play when it passes half the track or 4 minutes; tracks under 30 s never count. Each start
  of an entry can count once. Title, artist and album are copied into the play so history survives renamed or deleted
  files. Play counts show on the album page (chip) and per track.
- **Stats page** (new nav entry): totals (plays, time listened, tracks, albums, artists), top albums, top tracks, top
  artists and recently played; all time, last 30 days, last 7 days. Albums and tracks are clickable.

## Changes

### `server/userdata.py` (new), `server/database.py`, `server/config.py`
- `user.db` schema (tags, likes, plays), attach on connect; album and track queries carry tags, liked, plays.

### `server/player.py`, `server/handler.py`
- Listening time and play recording; liked flag on the playing track; `/api/tags`, `/api/albums/<id>/tags`, `/api/like`,
  `/api/liked/tracks`, `/api/stats`.

### `static/`
- `js/stats.js` (new), `js/album.js` (hearts, tag editor, plays), `js/library.js` (chips, liked tracks), `js/search.js`,
  `js/player.js` (bar heart), `js/router.js`, `index.html` (Stats view and nav), `styles.css`.

### `tests/test_userdata.py` (new)
- Play rule; tags (cleanup, counts, 404); likes; plays and statistics; everything survives deleting `library.db` and
  rescanning.

### Docs
- `README.md` (back up `user.db`), `docs/PLAN.md`, `CLAUDE.md` (code map, backlog).

## Verification

- `python -m unittest discover -s tests`: 30 tests pass; ruff, bandit, `node --check` clean.
- Running server restarted on this branch: full library rescanned (1,338 albums), search and stats answer, album page
  shows the heart, the tag field and track hearts, no console errors. No test tags or likes were added to the real data.

## Files modified

| File | Change |
|------|--------|
| `server/userdata.py`, `server/database.py`, `server/config.py` | Owner data store and queries |
| `server/player.py`, `server/handler.py` | Play counting, API |
| `static/js/*.js`, `static/index.html`, `static/styles.css` | Hearts, tags, chips, Stats page |
| `tests/test_userdata.py` | New tests |
| `README.md`, `docs/PLAN.md`, `CLAUDE.md` | Docs |
