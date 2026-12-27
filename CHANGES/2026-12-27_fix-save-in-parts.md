# A long queue saved away from home: two small corrections

## Intent
**Prompts summary:** found by the reader of "Playlists away from home". Both only with more than 4,000 tracks, which go in parts there.

## Design
- A part is refused after the window for the name was closed: the message no longer says "press Save again". And what ends then leaves a window alone that is open for something else.
- Save pressed again: what is missing is counted from the playlist at the end, so tracks that are gone from the library are still told.

## Changes
- `static/js/playlists.js`: `make`, `named`

## Verification
- `tests/screenshots/views.spec.js`: both cases, they fail on the code before.

## Files modified
- `static/js/playlists.js`, `tests/screenshots/views.spec.js`
