# fix: backups from before another folder was chosen are in the list

## Intent
Prompts summary: a look over the server for faults.

## Design
- Once another backup folder was chosen in Settings, the backups made before in the app's own folder were still on the disk, but not in the list, and could not be restored or downloaded. The list shows those of both folders now, the newest first.
- Only the chosen folder is cleared of old backups, as before.

## Changes
- `server/backup.py`: `_local_files`

## Verification
- A new test, which failed before

## Files modified
- `server/backup.py`, `tests/test_backup.py`
