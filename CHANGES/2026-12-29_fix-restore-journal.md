# fix: a restore that fails keeps the last changes, and one that is cut stays whole

## Intent
Prompts summary: a look over the server for faults; a restore tried with a power cut and with a disk that cannot be written.

## Design
- When a restored database could not be put in place, Settings said "your data is as it was", but the old database's journal was gone, and with it the last likes and plays. The journal is set aside now, comes back when the move fails, and goes only when the restored file is in place.
- What was unpacked is written to the disk before it counts as a restore that waits: after a power cut its files could be empty.
- The form of the data, of a backup and of the answers is the same.

## Changes
- `server/backup.py`: `_replace_database`, `_on_disk`

## Verification
- New tests, which failed before: the power goes and the next start cannot write; the old journal is not read into the restored database; every unpacked file is on the disk

## Files modified
- `server/backup.py`, `tests/test_backup.py`
