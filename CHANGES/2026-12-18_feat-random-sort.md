# feat: a Random sort and a shuffle button for the albums

## Intent
A quick feature, also used to try the update from wax-player's page on the NAS with the next release.

Prompts summary:
- "On the main page with the main grid I want a random button that uses a random sort."
- Once built and merged, release a new version and test the update from the app.

## Design
- **Random is a sort like the others.** The album sort menu gets a fifth item, Random, after Year. It is saved in `wp.sort` like
  the other choices, so the library opens in a random order once it was chosen.
- **The button shuffles.** A shuffle icon beside the menu picks Random and makes a new order at each press. It is lit while the
  albums are in a random order (`aria-pressed`).
- **The order stays until the next shuffle.** The order comes from a seed and each album's id (a 32-bit integer hash), not from
  `Math.random()` in the sort, so a redraw (a rescan, a like, a search typed then cleared) does not mix the albums again. A new
  seed is drawn at each press, when Random is chosen from the menu, and at each visit of the page.
- **Albums only.** Lists (artists, genres, tags) and the tracks have no random order: the button is hidden there.
- Nothing changes on the server, in the API or in the demo.

## Changes
- `static/index.html`: the shuffle button (`#shuffle-albums`) beside the sort menu.
- `static/js/library.js`: `_shuffleSeed`, `_shuffleRank`, `shuffleAlbums`; the `random` sorter; a new seed when Random is chosen.
- `static/js/browse.js`: Random in `ALBUM_SORTS`; the button hidden on lists and lit while Random is on.
- `tests/screenshots/views.spec.js`: a test of the shuffle (every album once, the order kept on a redraw, a new order on a press,
  the choice saved, the button hidden on lists).

## Verification
- `npx playwright test` in the test image: all pass; the new shuffle test on desktop and phone.
- Screenshots updated (the toolbar has one more button, the sort menu one more item) and looked at.
- `node --check` on the changed scripts; `tests.test_design_tokens` passes (no new colour).

## Files modified
- `static/index.html`
- `static/js/library.js`
- `static/js/browse.js`
- `tests/screenshots/views.spec.js`
- `tests/screenshots/desktop/*.png`, `tests/screenshots/mobile/*.png` (updated pictures)
- `CHANGES/2026-12-18_feat-random-sort.md`
