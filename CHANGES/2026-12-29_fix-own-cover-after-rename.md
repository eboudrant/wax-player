# fix: "Use my files" stays chosen when a folder is renamed

## Intent
Prompts summary: a look over the server for faults with real data.

## Design
- "Use my files" on an album's cover also says: look for no other. After its folder was renamed that was forgotten, and an album without a picture of its own got one from the internet. It goes with the album now, as a chosen cover does.

## Changes
- `server/userdata.py`: `move_album_keys`

## Verification
- A new test, which failed before

## Files modified
- `server/userdata.py`, `tests/test_moved.py`
