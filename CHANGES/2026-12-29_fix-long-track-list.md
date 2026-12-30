# fix: the list of tracks waits no longer the further one scrolls

**Date:** 2026-12-29
**Type:** fix

## Intent
Prompts summary: the long lists of a large library: what draws everything again, loses the place, or waits.

## Design
- Tracks come 200 at a time while scrolling, and each page drew all the rows again. The new rows now go behind those that are there
  (`_addTrackRows`), so a row that is hovered, or has the keyboard, stays the same one.
- Rows far from the screen are not laid out (`content-visibility`), as on the wall.

## Changes
- `static/js/browse.js`, `static/styles.css`

## Verification
- 5,000 invented tracks, a phone's page, the processor slowed down four times: the next 200 took 3.5 seconds, now 0.4
- A page test, on a phone and a desktop, which fails on the code before

## Files modified
- `static/`, `tests/screenshots/views.spec.js`
