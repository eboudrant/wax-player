# fix: a cue sheet that comes after its tracks is read

## Intent
Prompts summary: a look over the server for faults that hide or split an album.

## Design
- A rip without tags gets its names from the `.cue` beside it, but only when its tracks were read with the cue already there. While an album was copied, the first tracks kept "01" and the folder's name, the later ones had the right names: two albums, for good. A cue added or corrected later was never read at all.
- The library remembers which cue sheet (name, date, size) a folder's tracks were read with. Another one, and they are read again, once.
- The first scan after the update reads only folders with a cue where a track lacks a name or an artist: albums split before come together, and a library full of cue sheets is not read anew.
- The small `._name.cue` that macOS writes on a share is no cue sheet. It came first by name and was read in the place of the real one.

**What a user sees:** such an album is one album with its real names, whatever order its files came in.

## Changes
- `server/scanner.py`: `_note_cue`, `_new_cues`, `_cues_read`; `server/tags.py`: `is_cue`; `server/database.py`: the table `cues` in the library, which can always be made anew

## Verification
- New tests with real files, which failed before: the copy under way, a corrected cue, the first scan after the update, and that nothing is read twice

## Files modified
- `server/scanner.py`, `server/tags.py`, `server/database.py`, `tests/test_new_music.py`
