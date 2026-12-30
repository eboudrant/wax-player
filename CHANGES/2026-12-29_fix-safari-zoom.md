# fix: a tap in a field no longer leaves the page enlarged on an iPhone

**Date:** 2026-12-29
**Type:** fix

## Intent
Prompts summary: look at the page in Safari on an iPhone and an iPad, also at the dialogs above the keyboard.

## Design
An iPhone enlarges the page when a field with letters smaller than 16 px is tapped (Edit album, the tag field, the settings) and leaves it so when the
keyboard goes: Save and the right side of the page are out of sight, even after a reload. With a largest scale in the page's `viewport` it does
not. Two fingers still enlarge the page there, as large as before: tried. In other browsers that line would take the two fingers away too, so it is
written only where `navigator.standalone` exists, which is Apple's phones and tablets.

## Changes
- `static/js/helpers.js`

## Verification
- Safari on an iPhone (simulator): Edit album with the keyboard, before and after; two fingers. On an iPad nothing changes
- A page test that fails without the change

## Files modified
- `static/js/helpers.js`, `tests/screenshots/views.spec.js`
