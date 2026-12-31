# Compressed music away from home is no experiment any more

## Intent
"I'd like to move it out of experimental asap": the switch has a place of its own, off by default as before, and stays as each server has it.

## Design
- Settings > Wax Everywhere, under "Mobile data": that page is about listening away from home, and at home the switch changes nothing.
- The same setting, words and address (`/api/settings/small_stream`): whoever had it on has it on, and nobody else gets it by an update.
- In the settings as a list (`/api/settings`) it moves from the page "experimental" to a page "outside", "Wax Everywhere".

## Changes
`static/index.html`, `static/js/settings.js`: its place, and "Find a setting". `server/settingslist.json`. `docs/listen-from-outside.md`: when to turn it on.

## Verification
- `tests/test_settingslist.py`; page tests of both pages, with new pictures.

## Files modified
As above; `tests/screenshots/views.spec.js` and pictures, `tests/browser-player.test.js`, `shared/examples/settings.json`, `CLAUDE.md`; comments in `server/`.
