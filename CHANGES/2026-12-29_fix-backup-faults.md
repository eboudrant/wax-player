# fix: three faults of backups and restoring

## Intent
Prompts summary: look over the server for real faults, first where one would cost data.

## Design
- Of the copies made before a restore the last five are kept. Restoring the oldest of them made a new one first, and that took the chosen one away before it was read: nothing was restored, and it was gone. The chosen one is kept now; the next restore counts to five again.
- A zip knows no date before 1980. One file dated earlier (a machine whose clock was not set) stopped every backup and every restore, and the start of a new version. Such a file gets the first date a zip knows, and a clock after 2107 does no harm either. And whatever goes wrong with a backup is said in Settings and never stops the start.
- When the disk or share of a backup folder that was chosen in Settings is away, the folder was made again on the local disk, and the backup there was reported as good. Now the backup fails and says that the folder is not there. A restore says that the data could not be backed up first, and restores nothing. The one before a new version is made in wax-player's own folder then, as that version may change the data, and Settings says where it is. Choosing the folder again makes it, as before; the folder that wax-player uses by itself, or that `BACKUP_DIR` names, is still made when it is missing.
- With a clock that is behind, a new backup is the oldest by its name, and was thrown away as soon as it was made; a restore then went on without its safety copy. The one just made is always kept, on Google Drive too.
- Not seen: a share that is away while its empty folder is still there.

## Changes
- `server/backup.py`: `make_zip`, `_write_zip`, `prune`, `run`, `before_new_version`, `restore`, `prune_drive`

## Verification
- `tests/test_backup.py`, `tests/test_gdrive.py`: each fails without the change. Tried with the real server: a backup and a safety copy made by 26.32.0 restored by this one, and this one's backup restored by 26.32.0's code

## Files modified
- the files above
