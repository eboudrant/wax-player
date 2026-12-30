# fix: Safari's bars on a phone follow the theme

**Date:** 2026-12-29
**Type:** fix

## Intent
Prompts summary: look at the page in Safari on an iPhone and an iPad, in the theme Wax, light and dark, and when the setting changes while it is open.

## Design
Safari on a phone does not read the page's `theme-color`. It takes the colour of its bars from the page when something new appears at the edge, and
keeps it: black bars around a white page after a change of theme or of the phone's light and dark, even after a reload, and a black bar below after a
dialog closed. So after such a change a thin strip in the page's own colour is at the top and the bottom for a quarter of a second, only in Safari
on a phone or tablet. It takes no taps, and is in the colour that is there anyway.

## Changes
- `static/wax-design/theme.js`: `lookAgain`
- `static/js/modal.js`: asks for it when the last dialog has closed

## Verification
- Safari on an iPhone and an iPad (simulator): themes, light and dark, dialogs, the drawer
- Page tests that fail without the change; none of it in another browser or the Home Screen app

## Files modified
- `static/wax-design/theme.js`, `static/js/modal.js`, `docs/design-system.md`, `tests/screenshots/views.spec.js`
