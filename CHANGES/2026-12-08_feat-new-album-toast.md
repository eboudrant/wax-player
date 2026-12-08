# feat: a toast when a new album shows up, with Go to and Play

## Intent
New music is found between scans (the folder check); the page now says so when a new album appears.

Prompts summary:
- "add a popup toast when a new album was detected?", then "with a button go to and play"

## Design
- The page compares its album list before and after each refresh (`loadAlbums`): an album with a new id in a folder the
  library did not have is new. A regrouping (discs merged, a box set found: another id, a known folder) is not, nor the
  page's first list.
- One toast per new album: its cover, "New album" (or "New album, arriving" while it is still being copied), its title
  and artist, **Go to** (its page) and **Play** (from the first track). It stays 8 s, longer while the pointer is on it,
  or until closed.
- More than 3 at once (a whole folder copied): one toast, "4 new albums", with **Show** (the library, newest first).
- `actionToast` in helpers.js: a toast with a cover, a label, two lines and buttons, usable elsewhere.
- Nothing on the server: every open page shows its own.

## Changes
- `static/js/helpers.js`: `actionToast`.
- `static/js/library.js`: `_announceNewAlbums`, `showRecentAlbums`, the first list not announced.
- `static/styles.css`: the action toast.
- `tests/screenshots/views.spec.js`: the toast test; `toast-new-album.png`.

## Verification
- Screenshot test: a regrouped album gives no toast; a new album one, with its label and artist; Play sends
  `{album_id, index: 0}`; Go to opens its page; 4 new albums one toast whose Show sorts the library by Recent. Run 5
  times in a row: stable.
- The whole screenshot suite passes; `node --check`.

## Files modified
- `static/js/helpers.js`, `static/js/library.js`, `static/styles.css`
- `tests/screenshots/views.spec.js`, `tests/screenshots/{desktop,mobile}/toast-new-album.png`
- `CHANGES/2026-12-08_feat-new-album-toast.md`
