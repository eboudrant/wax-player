# Backups: nothing is lost by bad luck

## Intent
Three cases in which a backup, or the connection to Google Drive, could go without anybody wanting it.

Prompts summary: fix what concerns people's backups before the next release, in both servers.

## Design
- The connection to Google Drive stays when its file cannot be read for a moment. Nothing is written over it, and the message says to try again.
- A backup whose name is from the future, made while the clock ran ahead, pushes no other one out. As many of them stay as are to be kept, until their day has come.
- A backup is written to the disk before it gets its name, and only then an old one is removed.
- A backup on Google Drive can be restored whatever its size. Before it is fetched, the disk must have twice its size free.
- The Kotlin server reads and writes backups of more than 2 GB, as the Python server does.

## Changes
- `server/gdrive.py`, `server/backup.py`, and their Kotlin twins.
- `server-kotlin/base/.../digests.kt`: the Zip64 form.

## Verification
- `tests/test_gdrive.py`, `tests/test_backup.py` and the Kotlin tests: half a file, a folder in its place, a disk in trouble; 30 backups from the future and 30 true ones, a new one each day, also with a clock that was never set, and the same on the Drive.
- `DigestsTest.kt`: Python reads what Kotlin wrote and the other way round, with a small limit; 66,000 files.
- Not yet: one real backup of more than 2 GB with the finished program.

## Files modified
- `server/gdrive.py`, `server/backup.py`, `tests/test_gdrive.py`, `tests/test_backup.py`
- `server-kotlin/base/src/main/kotlin/base/digests.kt`, `server-kotlin/server/src/main/kotlin/server/gdrive.kt`, `backup.kt`, and the tests
