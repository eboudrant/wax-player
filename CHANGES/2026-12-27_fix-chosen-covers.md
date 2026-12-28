# A cover you chose stays yours

## Intent
**Prompts summary:** read the server's code for faults, each with a test, and correct the small ones. These two are from the covers and the backup.

## Design
- **The automatic search.** For albums without a cover, the server looks for one in the background. It made its list at the start and worked through it, about a second or more for each album. An album whose cover was chosen
  meanwhile was still on the list: the choice was written over by the cover found, or by "nothing found". Now such an album is passed over, and what is found while the choice is made is dropped. "Use my files" counts as a
  choice too.
- **A scan.** It makes the pictures of all new and changed albums, which is long the first time, and then wrote over a cover chosen in the meantime. The choice came back with the next scan. Now it stays.
- **The backup.** It holds the pictures of the covers that were chosen, but left out those chosen among the pictures of the album's own folder: a scan would make them again. A scan makes only the one picture it takes by itself.
  After a restore on a new computer, such an album had no picture to show. Now they are in the backup, each a few hundred KB at most.

## Changes
- `server/covers.py`: `_store`, `_owner_chose`, `_apply`, `auto_pick`, `run_auto_pass`; `server/scanner.py`: `refresh_art`; `server/backup.py`: `_chosen_cover_files`

## Verification
- Tests for both; each fails on the code before.

## Files modified
- `server/covers.py`, `server/scanner.py`, `server/backup.py`, `tests/test_covers.py`, `tests/test_backup.py`
