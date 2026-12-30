# fix: a name in a tag has an end

## Intent
Prompts summary: tidier checks of what comes from files.

## Design
- A title, an artist, an album or a genre is kept up to 10,000 characters. Nobody has a longer one; a broken file can.
- Music files are never changed.

## Changes
- `server/tags.py`: `nfc`

## Verification
- A test with names of 600,000 characters, which failed before

## Files modified
- `server/tags.py`, `tests/test_tags.py`
