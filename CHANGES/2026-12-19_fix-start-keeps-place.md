# fix: a place opened while the library loads is kept

## Intent
Two page tests failed now and then, and left `main`'s checks red after PR 139. One had found a real mistake in the page; the other is
Chrome measuring a text one pixel wider now and then. `main` has to be green for 0.10.0.

Prompts summary:
- "Yes, fix them" (tests that fail now and then), then the checks of `main` before the 0.10.0 release.

## Design
- **The mistake.** The page notes the address it was opened with, loads the library, then goes to that address. A tab chosen meanwhile
  (Genres, say) was left for the first address: on a slow link, the page jumped back to the albums. It now goes to the first address
  only when nothing else was opened while it loaded.
- **The card's picture.** In about 1 fresh browser of 35, Chrome sets "What's new" in 96 pixels instead of 95, with the same fonts
  loaded, and the words move by one pixel: 188 pixels differ. A button of a fixed width does not change that. The picture of this card
  allows 250 different pixels (of about 38,000); its words are compared exactly, as before.

## Changes
- `static/js/init.js`: the address at the start is used only when the page is still where the start put it.
- `tests/screenshots/views.spec.js`: a tab opened while the album list is held back (from the library, a tag list and an album's
  address); the card's picture allows the pixel.

## Verification
- With the old page, 4 of the 6 new test runs fail; with the new one, the new tests and the shuffle test pass 4 times each, on both
  sizes (32 runs).
- 331 fresh browsers measured for the card: the one-pixel shift is the only difference seen.
- The whole page test suite passes.

## Files modified
- `static/js/init.js`
- `tests/screenshots/views.spec.js`
- `CHANGES/2026-12-19_fix-start-keeps-place.md`
