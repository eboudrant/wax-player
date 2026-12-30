# fix: Play works in the tab one looks at, also when another tab was the player

**Date:** 2026-12-29
**Type:** fix

## Intent
Prompts summary: look at the page in Safari on an iPhone, playing in the browser, and back from another page.

## Design
When the browser itself is the device, one of its tabs is the player. Two tabs open, or the page left for another website and opened again, and it could
be the tab nobody sees. A phone lets no hidden tab start to sound: Play did nothing, however often it was tapped, and nothing was said. Now what starts music
(Play, next, previous, an album, a row of the queue or of the history) first makes the page one looks at the player, as choosing "This browser" does.
Music that plays already stays in its tab, and is told from here as before.

## Changes
- `static/js/browser-player.js`: `comeHere`
- `static/js/player.js`, `static/js/history.js`: ask for it before what starts music

## Verification
- Safari on an iPhone (simulator), two tabs: Play did nothing before, and goes on where the music was now
- A page test that fails without the change, and one that music in another tab stays there

## Files modified
- `static/js/browser-player.js`, `static/js/player.js`, `static/js/history.js`, `tests/screenshots/views.spec.js`
