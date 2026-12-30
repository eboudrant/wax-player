# Three small corrections

## Intent
Small things that were left from the last versions. Prompts summary: the short list for the next version.

## Design
- What the titles of a podcast begin with is worked out without holding the database: for a long feed that takes a moment, and everybody
  else had to wait for it. When the feed is written anew meanwhile, the result is not kept.
- An album whose label could not be asked is named in the log, by its number.
- A page test answered before the page had asked. It waits now.

## Changes
- `server/podcasts.py` `_short`, and who calls it; `server/labels.py`: one line in the log.
- `docs/development.md`: movement is less smooth with `STYLE_SCRIPT=1`.

## Verification
- Tests that fail before: the database is free while the titles are looked at, whoever asks for them.
- A test for titles that are written anew at that very moment.

## Files modified
- `server/podcasts.py`, `server/labels.py`, `docs/development.md`
- `tests/test_podcasts.py`, `tests/test_labels.py`, `tests/screenshots/views.spec.js`
