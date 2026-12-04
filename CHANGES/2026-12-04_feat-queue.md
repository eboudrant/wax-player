# feat: play next, add to queue, and an Up next panel

**Date:** 2026-12-04
**Type:** Feature

## Intent

Build what plays after the current track instead of replacing it: "Play next" and "Add to queue" on albums and tracks,
and a panel to see and edit the queue.

### Prompts summary

1. Chose queue and search as the next features while testing on the Mac (NAS deployment later).
2. Asked for "add to queue" and "play next", then to go ahead with these features.

## Design

- **Stable queue entries.** The media URL used to carry the queue position (`?q=<n>`), which breaks as soon as entries
  are removed or reordered: the track the renderer reports would map to the wrong entry. Each entry now has its own id
  (`/media/<track>.<ext>?e=<entry>`), so the current track is found wherever it moved, even if the same track is
  queued twice.
- **Gapless follows edits.** The player remembers which entry it sent with `SetNextAVTransportURI`. When an edit changes
  what comes after the current track (play next, move, remove), the new next entry is sent again. If the next entry is
  removed and nothing follows, the renderer's next URI is cleared; at the natural end of the queue nothing is sent
  (an empty NextURI was never tried on the Evo).
- **Operations:** add (at the end, or right after the current track), remove (not the playing track), move (the
  current track stays current), jump, clear upcoming. Adding works with nothing playing; Play starts the queue.
  A `queue_version` in the player state tells the UI when to reload the list.
- **UI:** "Play next" and "Add to queue" buttons on the album page; the same two actions on each track (shown on hover,
  always visible on touch screens); an "Up next" button in the now-playing bar opens a panel with Now playing, Up next
  (count) and the tracks already played (dimmed): tap to play, move up / down, remove, "Clear upcoming". The bar also
  shows when tracks are queued but not started ("3 tracks queued, press play").

## Changes

### `server/player.py`
- `Entry` ids, `?e=` URLs, `add`, `add_album`, `remove`, `move`, `jump`, `clear_upcoming`, `queue_view`, `queue_version`;
  SetNext re-sent on edits; resume starts a queue that was never played.

### `server/database.py`, `server/handler.py`
- `get_tracks()` for the queue view; `GET /api/player/queue`, `POST /api/player/queue/{add,remove,move,jump,clear}`.

### `static/`
- `js/player.js` (queue commands, Up next panel), `js/album.js` (buttons, track actions), `index.html` (panel, bar button),
  `styles.css`.

### `tests/test_player.py`
- Queue editing without a renderer (insert next, move, remove, index bookkeeping, clear, entry ids), and against the fake
  renderer: "play next" while a track plays is followed gaplessly (Tone 1, Tone 3, Tone 2).

### `docs/PLAN.md`
- Phase 2 status.

## Verification

- `python -m unittest discover -s tests`: 24 tests pass; ruff, bandit, `node --check` clean.
- Not yet tried on the Evo in the browser: the running server keeps the previous code until it is restarted.

## Files modified

| File | Change |
|------|--------|
| `server/player.py` | Entry ids, queue operations, SetNext on edits |
| `server/database.py`, `server/handler.py` | Queue view query, queue routes |
| `static/js/player.js`, `static/js/album.js`, `static/index.html`, `static/styles.css` | Queue UI |
| `tests/test_player.py` | Queue tests |
| `docs/PLAN.md` | Phase 2 status |
