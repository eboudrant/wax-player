# fix: the player of the theme Wax without the rings

**Date:** 2026-12-29
**Type:** fix

## Intent
Prompts summary: the owner tried the theme: "it's good except the cicles in the player, let's remove that".

## Design
No grooves in the player's bar, on the Now Playing screen and around the big meters, in both faces: plain black. The rest of the theme stays. What told
the page where the cover is goes with them, nothing else used it.

## Changes
- `static/styles.css`, `static/js/nowplaying.js`, `docs/design-system.md`

## Verification
- A page test; the pictures of the theme made again

## Files modified
- `static/styles.css`, `static/js/nowplaying.js`, `docs/design-system.md`, `tests/screenshots/`
