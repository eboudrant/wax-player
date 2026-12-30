# fix: the queue keeps the tracks of a renamed folder

## Intent
Prompts summary: a look over the server for faults with real data.

## Design
- A folder renamed or moved is recognised, and likes, tags, plays and playlists follow. But its tracks came back under new ids: they left the play queue, open pages had to be loaded anew, and the song that played stopped at the device's next request.
- A track that is found again in the scan that brings it keeps the id it had. An id that somebody may use already is never changed: a copy that was there before keeps its own.
- A queue saved before the rename and read after a restart finds the tracks by the names they have now.

**What a user sees:** renaming a folder while it plays, or while it waits in the queue, changes nothing there.

## Changes
- `server/moved.py`: `begin`, `_keep_ids`; `server/scanner.py`; `server/database.py`: `track_ids_by_path`

## Verification
- New tests, which failed before: a folder renamed, a file renamed inside its album, the search, a restart, and a copy that was there already

## Files modified
- `server/moved.py`, `server/scanner.py`, `server/database.py`, `tests/test_moved.py`
