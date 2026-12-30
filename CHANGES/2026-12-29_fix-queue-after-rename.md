# fix: the queue keeps the tracks of a renamed folder

## Intent
Prompts summary: a look over the server for faults with real data.

## Design
- A folder renamed or moved is recognised, and likes, tags, plays and playlists follow. But its tracks came back under new ids: they left the play queue, open pages had to be loaded anew, and the song that played stopped at the device's next request.
- A track that is found again in the scan that brings it keeps the id it had. An id that somebody may use already is never changed: a copy that was there before keeps its own.
- A queue saved before the rename and read after a restart finds the tracks by the names they have now, also when another file took the old name since. One saved in the middle of the scan keeps them too.
- Open pages are told of the new list once the tracks have their ids back.
- Not covered: a folder that is a large part of the library, or one that is still being copied into when it is renamed. Its files are taken as gone in a later scan than the one that found the new ones, so the queue loses them, as before.

**What a user sees:** renaming a folder while it plays, or while it waits in the queue, keeps its songs there once the new name was found.

## Changes
- `server/moved.py`: `begin`, `_keep_ids`; `server/scanner.py`; `server/database.py`: `track_ids_by_path`

## Verification
- New tests: a folder renamed, a file renamed inside its album, the search, a restart, names used again by other files, a queue saved in the middle of a scan; and a copy that was there already, which keeps its ids as before

## Files modified
- `server/moved.py`, `server/scanner.py`, `server/database.py`, `server/player.py`, `tests/test_moved.py`
