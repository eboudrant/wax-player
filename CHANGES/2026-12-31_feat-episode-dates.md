# An episode always shows its date

**Date:** 2026-12-31
**Type:** feat

## Intent
**Prompts summary:** the date an episode came out should be seen also when it is begun or played.

## Design
- On a podcast's page: "Nov 7 · 1 h 12 left" when begun, a check and "Oct 3 · 2 h 37" when played. The check says it, so the word "Played" is for screen readers only.
- Among other things (liked episodes, the one to go on with, playlists, Up next) the podcast's name comes first: "Night Drive · Nov 7 · 1 h 12 left".
- Too narrow: the name is cut, never the date or the time. In a playlist on a phone what is left is only the line below, and read out. An episode whose feed has no date shows none.

## Changes
- `Podcasts.beside` writes that line for every list.
- A line of the queue and the track that plays say `published` too, as an episode did everywhere else already.

## Verification
- `tests/test_mixed_queue.py`, `tests/screenshots/views.spec.js` (each list, a long name on a phone, no date, the narrowest phone).

## Files modified
- `server/podcasts.py`, `static/js/podcasts.js`, `static/js/player.js`, `static/js/playlists.js`, `static/styles.css`, `shared/api.json`, `demo/fake-api.js`, `tests/test_mixed_queue.py`, `tests/screenshots/`
