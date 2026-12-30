# fix: a cue sheet that comes after its tracks is read

## Intent
Prompts summary: a look over the server for faults that hide or split an album.

## Design
- A rip without tags gets its names from the `.cue` beside it, but only when its tracks were read with the cue already there. While an album was copied, the first tracks kept "01" and the folder's name, the later ones had the right names: two albums, for good. A cue added or corrected later was never read at all.
- Each track in the library remembers the cue sheets (names, dates, sizes) it was read with. When its folder has others, it is read again. A sheet that cannot be read at that moment, or has no names in it, takes no name away; the first is tried again at the next scan. A track that seems damaged is read three times for a sheet, not at every scan.
- The first scan after the update looks at the sheets, and reads again only the tracks with a name from the file or the folder where the sheet has another: albums split before come together, and a library full of cue sheets is not read anew.
- A folder with a sheet for each disc: all of them are read. Until now only the first one was. An album in one single file is no longer called as its last song.
- The small `._name.cue` that macOS writes on a share is no cue sheet. It came first by name and was read in the place of the real one.

**What a user sees:** such an album is one album with its real names, whatever order its files came in.
- In a sheet "with gaps", the names of a song stand above the `FILE` line of its own file, after the pause at the end of the file before. They go to the file where the song begins; they were given to the one before.

## Changes
- `server/scanner.py`: `_note_cue`, `_other_cue`; `server/tags.py`: `read_cue`, `cue_knows_more`; `server/database.py`: the column `tracks.cue` in the library, which can always be made anew

## Verification
- New tests with real files, which failed before: the copy under way, a corrected cue, the first scan after the update, a sheet that cannot be read, a track that cannot, two sheets in one folder, and that nothing is read twice

## Files modified
- `server/scanner.py`, `server/tags.py`, `server/database.py`, `tests/test_new_music.py`
