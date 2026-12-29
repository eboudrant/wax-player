# New music that a folder check missed

## Intent
**Prompts summary:** look over the server for places where an old answer is taken for a new one, or a folder check ends in the middle, and new music stays out of sight.

## Design
The folder check (every few minutes) looks only at the dates of folders. A folder with the date it had at the last look is not opened. So a date may only be noted for what was really seen:
- **A file that comes while its folder is listed.** The full scan listed a folder, then noted its date. A file that came between the two was in neither: its folder looked known. Now the date is read first, and noted
  once the folder is listed.
- **A folder or a file that could not be read for a moment** (a share that does not answer). The date was noted all the same, and the next checks passed it by. Now it is looked at again by the next check. A file that is
  damaged is still not read again until it changes. One that nobody may read is left to the full scans after an hour.
- **Likes, plays and playlists of moved files** wait for such a file too, for an hour at most: with a song missing, what was given to it could go to another one or stay behind.
- In all three cases the full scan found the music, by default within the hour. With the full scan turned off, only a change in the folder or a new start did.
- **When a folder check could read nothing new** no page is told to load its list again.
- **The page:** two lists of albums asked for at about the same time could come in the wrong order, and the older one stayed on the screen until the next change. Now an answer that was asked for earlier than the one shown is
  left out.

## Changes
- `server/scanner.py`: `walk`, `scan`, `_still_lost`, `_look_again`
- `static/js/library.js`: `loadAlbums`

## Verification
- `tests/test_new_music.py`: a file that comes just after the list, a file that cannot be read, a folder that cannot be listed or is gone for a moment; a linked folder stays out; the hour's limit. `tests/test_moved.py`: a song that
  cannot be read in its new place.
- `tests/test_outside.py`: a test that failed now and then asked a second time while the place of its first answer was not free yet. The first good answer counts now.
- Page test: the older list comes after the newer one. It fails without the change.

## Files modified
- `server/scanner.py`, `static/js/library.js`, `tests/test_new_music.py`, `tests/test_moved.py`, `tests/test_outside.py`, `tests/screenshots/views.spec.js`
