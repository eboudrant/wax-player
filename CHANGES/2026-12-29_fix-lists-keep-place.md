# fix: lists and pages stay where they were

**Date:** 2026-12-29
**Type:** fix

## Intent
Prompts summary: look through the web page for faults that a person can meet, on a phone first; each shown by a test that fails before.

## Design
- Up next went back to its top at each change: a track taken out, moved, or the next one beginning. Now the row at the top of the list stays where it
  is (`holdPlace`). Only opening the list shows what plays.
- The history dropped the pages it had loaded when another track began. The new one is put before them.
- An album's page was at its top again after Now Playing, and with the browser's Back from another place. It is where it was left; opened from somewhere in the app, it
  begins at its top. Without an answer it stays there, it does not go to the library.

## Changes
- `static/js/helpers.js` (`holdPlace`), `player.js`, `history.js`, `album.js`

## Verification
- Three page tests, on a phone and a desktop, which fail on the code before

## Files modified
- `static/js/`, `tests/screenshots/views.spec.js`
