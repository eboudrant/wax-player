# The copy buttons work at home

## Intent
The copy button beside the line for Google, in Settings > Outside, did not copy.
**Prompts summary:** copy button not working.

## Design
- Browsers let a page write to the clipboard the new way only with https or on localhost. At home wax-player is plain http, at the server's number, so no copy button of the page ever worked there: it left the copying to you, mostly with the text selected.
- The older way still works on such a page: a field that nobody sees, selected and copied. One function does both, and tells whether it worked. If neither does, the page says so as before.

## Changes
- `copyText` in `helpers.js`, used by the four copy buttons: the line for Google, an album's folder, a duplicate's folder, the device report.

## Verification
- A page test without the new way: the text is in the clipboard, on a page and in a dialog, the focus is back on the button and nothing is left behind.

## Files modified
`static/js/helpers.js`, `static/js/outside.js`, `static/js/album.js`, `static/js/settings.js`, `static/js/devicetest.js`, `tests/screenshots/views.spec.js`
